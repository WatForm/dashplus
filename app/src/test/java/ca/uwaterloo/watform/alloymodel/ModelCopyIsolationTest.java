package ca.uwaterloo.watform.alloymodel;

import static ca.uwaterloo.watform.alloymodel.Qname.*;
import static ca.uwaterloo.watform.parser.AlloyParser.alloyParseFromCharStream;
import static ca.uwaterloo.watform.parser.AlloyParser.parseExpr;
import static org.junit.jupiter.api.Assertions.*;

import ca.uwaterloo.watform.alloyast.expr.misc.AlloyDecl;
import ca.uwaterloo.watform.alloyast.expr.var.AlloyQnameExpr;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import org.antlr.v4.runtime.CharStreams;
import org.junit.jupiter.api.Test;

class ModelCopyIsolationTest {
  private static AlloyModel model(String source) {
    return new AlloyModel(
        alloyParseFromCharStream(CharStreams.fromString(source), "copy-isolation.als"));
  }

  private static void addSignatures(AlloyModel target, String source) {
    model(source).allSigParas().forEach(target::addPara);
  }

  private static void assertChildren(
      AlloyModel model, String parent, String extending, String subset) {
    assertEquals(List.of(thisQname(extending)), model.extendsChildren(thisQname(parent)));
    assertEquals(List.of(thisQname(subset)), model.inChildren(thisQname(parent)));
  }

  @Test
  void repeatedResolutionRebuildsBothKindsOfChildLinks() {
    AlloyModel model = model("sig A {} sig B extends A {} sig C in A {}");
    for (int pass = 0; pass < 3; pass++) {
      model.resolve();
      assertChildren(model, "A", "B", "C");
    }
  }

  @Test
  void extendingCopiesBeforeAndAfterResolutionDoesNotChangeOriginalHierarchyOrFacts() {
    for (boolean resolved : List.of(false, true)) {
      AlloyModel original =
          model("abstract sig A {} one sig B extends A {} lone sig C in A {} fact { some A }");
      if (resolved) original.resolve();
      AlloyModel copy = original.copy();
      addSignatures(copy, "some sig D extends A {} sig E in A {}");
      copy.addFact("copyOnly", parseExpr("some D"));
      for (int pass = 0; pass < 2; pass++) {
        copy.resolve();
        original.resolve();
        assertChildren(original, "A", "B", "C");
        assertEquals(2, copy.extendsChildren(thisQname("A")).size());
        assertEquals(2, copy.inChildren(thisQname("A")).size());
        assertEquals(
            new HashSet<>(List.of(thisQname("B"), thisQname("D"))),
            new HashSet<>(copy.extendsChildren(thisQname("A"))));
        assertEquals(
            new HashSet<>(List.of(thisQname("C"), thisQname("E"))),
            new HashSet<>(copy.inChildren(thisQname("A"))));
        assertFalse(original.allSigs().contains("this/D"));
        assertEquals(1, original.allConstraints().size());
        assertEquals(2, copy.allConstraints().size());
        assertTrue(copy.isAbstractSig(thisQname("A")));
        assertTrue(copy.isOneSig(thisQname("B")));
        assertTrue(copy.isLoneSig(thisQname("C")));
        assertTrue(copy.isSomeSig(thisQname("D")));
      }
    }
  }

  @Test
  void resolvingACopyLeavesOriginalFieldBoundsAndAritiesUnresolved() {
    AlloyModel original = model("sig A { f: A, g: A -> A }");
    Qname f = fieldQname("this", "A", "f");
    String bound = original.fieldExpr(f, "this").toString();
    AlloyModel copy = original.copy();
    copy.resolve();
    assertEquals(bound, original.fieldExpr(f, "this").toString());
    assertEquals(Optional.empty(), original.fieldArity(f));
    assertEquals(Optional.of(2), copy.fieldArity(f));
    original.resolve();
    assertEquals(original.fieldExpr(f, "this").toString(), copy.fieldExpr(f, "this").toString());
    copy.fieldProduct(f).add(thisQname("A"));
    assertTrue(original.fieldProduct(f).isEmpty());
    // Field iteration order is part of inherited field lookup, and must survive copying.
    assertEquals(original.allFieldQnames(), copy.allFieldQnames());
  }

  @Test
  void unrelatedFieldOverloadPreservesOwnerRelativeBindingAndArity() {
    String initial = "sig A {} sig S { a: set A, f: a }";
    String addition = "sig T { a: set A }";
    AlloyModel extended = model(initial);
    extended.resolve();
    addSignatures(extended, addition);
    for (AlloyModel candidate : List.of(extended, model(initial + " " + addition),
        model("sig A {} " + addition + " sig S { a: set A, f: a }"))) {
      for (int pass = 0; pass < 2; pass++) {
        candidate.resolve();
        Qname f = fieldQname("this", "S", "f");
        var bound = assertInstanceOf(AlloyQnameExpr.class, candidate.fieldExpr(f, "this"));
        assertEquals(fieldQname("this", "S", "a"), alloyQnameExprToQname(bound));
        assertEquals(Optional.of(2), candidate.fieldArity(f));
        assertEquals(3, candidate.allConstraints().size());
      }
    }
  }

  @Test
  void resolvingACopyLeavesOriginalCallableArgumentsBodiesAndResultsUnresolved() {
    AlloyModel original = model("sig A {} pred p[x: A] { some x } fun f[x: A]: A { x }");
    Qname f = thisQname("f");
    Qname p = thisQname("p");
    String body = original.predFunBody(p).toString();
    String result = original.funResultExpr(f).toString();
    List<String> arguments = original.predFunArgDecls(f).stream().map(Object::toString).toList();
    AlloyModel copy = original.copy();
    copy.resolve();
    assertEquals(body, original.predFunBody(p).toString());
    assertEquals(result, original.funResultExpr(f).toString());
    assertEquals(arguments, original.predFunArgDecls(f).stream().map(Object::toString).toList());
    assertEquals(List.of(Optional.empty()), original.predFunArgArities(f));
    assertEquals(Optional.empty(), original.predFunReturnArity(f));
    original.resolve();
    assertEquals(List.of(Optional.of(1)), copy.predFunArgArities(f));
    assertEquals(Optional.of(1), copy.predFunReturnArity(f));
    assertEquals(original.predFunArgDecls(f).toString(), copy.predFunArgDecls(f).toString());
    assertEquals(original.funResultExpr(f).toString(), copy.funResultExpr(f).toString());
  }

  @Test
  void callableOverloadListsAreIndependent() {
    AlloyModel original = model("sig A {} pred p[x: A] { some x }");
    AlloyModel copy = original.copy();
    AlloyDecl x = new AlloyDecl("x", null, parseExpr("A"));
    AlloyDecl y = new AlloyDecl("y", null, parseExpr("A"));
    copy.addPred("p", List.of(x, y), List.of(parseExpr("x = y")));
    // The same new overload is legal in each separate model.
    original.addPred("p", List.of(x, y), List.of(parseExpr("x != y")));
    assertDoesNotThrow(copy::resolve);
    assertDoesNotThrow(original::resolve);
  }

  @Test
  void copiedCallableRecordsOwnTheirNestedArgumentsAndReturnData() {
    var original =
        PredFunData.FunData(
            ca.uwaterloo.watform.utils.Pos.UNKNOWN,
            List.of(new AlloyDecl("x", null, parseExpr("0"))),
            parseExpr("0"),
            parseExpr("x"));
    original.argInfoList.getFirst().arity = Optional.of(1);
    original.resultInfo.orElseThrow().arity = Optional.of(1);
    original.isResolved = true;
    var copy = new PredFunData(original);
    assertTrue(copy.isResolved);
    // These holders are mutable even though the expressions they refer to are shared.
    copy.argInfoList.getFirst().arity = Optional.of(2);
    copy.argInfoList.getFirst().decl = new AlloyDecl("y", null, parseExpr("1"));
    copy.resultInfo.orElseThrow().arity = Optional.of(2);
    copy.resultInfo.orElseThrow().expr = parseExpr("1");
    copy.argInfoList.clear();
    assertEquals(1, original.argInfoList.size());
    assertEquals("x", original.argInfoList.getFirst().decl.getName());
    assertEquals(Optional.of(1), original.argInfoList.getFirst().arity);
    assertEquals(Optional.of(1), original.resultInfo.orElseThrow().arity);
    assertEquals("0", original.resultInfo.orElseThrow().expr.toString());
  }

  @Test
  void resolvingACopyDoesNotQualifyOriginalImportParameters() {
    AlloyModel original = model("open util/ordering[A] as order\nsig A {}");
    List<Qname> parameters = List.copyOf(original.importTable.get("order").sigParamValues);
    AlloyModel copy = original.copy();
    copy.resolve();
    assertEquals(parameters, original.importTable.get("order").sigParamValues);
    assertEquals(List.of(thisQname("A")), copy.importTable.get("order").sigParamValues);
    original.resolve();
    AlloyModel resolvedCopy = original.copy();
    resolvedCopy.importTable.get("order").sigParamValues.clear();
    assertEquals(List.of(thisQname("A")), original.importTable.get("order").sigParamValues);
    assertEquals(
        original.importTable.keySet().stream().toList(),
        copy.importTable.keySet().stream().toList());
  }

  @Test
  void commandResolutionAndScopeMapsAreIndependentBeforeAndAfterResolution() {
    AlloyModel original =
        model(
            "sig A {} pred p[x: A] { some x } assert a { some A } run p for 3 but exactly 2 A"
                + " expect 1\n"
                + "check a for 3\n"
                + "run { some A } for 3");
    var unresolvedScopes = new HashMap<>(original.getGivenScopes(0));
    AlloyModel copy = original.copy();
    copy.resolve();
    assertEquals(unresolvedScopes, original.getGivenScopes(0));
    original.resolve();
    for (int command = 0; command < 3; command++) {
      assertEquals(
          original.getCmdFormula(command).toString(), copy.getCmdFormula(command).toString());
      assertEquals(original.getGivenScopes(command), copy.getGivenScopes(command));
      assertEquals(original.getDefaultScope(command), copy.getDefaultScope(command));
      assertEquals(original.getExpect(command), copy.getExpect(command));
    }
    AlloyModel resolvedCopy = original.copy();
    resolvedCopy.getGivenScopes(0).put(thisQname("A"), SigScope.NonExactScope(5));
    assertEquals(2, original.getGivenScopes(0).get(thisQname("A")).getValue());
    assertTrue(original.getGivenScopes(0).get(thisQname("A")).isExact());
    assertEquals(5, resolvedCopy.getGivenScopes(0).get(thisQname("A")).getValue());
  }

  @Test
  void copiesPreserveTheSemanticModelCreationMode() {
    AlloyModel original = model("sig A {}");
    original.createSM = false;
    AlloyModel copy = original.copy();
    addSignatures(copy, "sig B {}");
    assertEquals(2, copy.allSigParas().size());
    assertFalse(copy.allSigs().contains("this/B"));
    assertFalse(copy.createSM);
  }

  @Test
  void hierarchyErrorsRemainExplicit() {
    assertThrows(AlloyModelError.class, () -> model("sig A in B {} sig B in A {}").resolve());
    assertThrows(
        AlloyModelError.class, () -> model("sig A {} sig B in A {} sig C extends B {}").resolve());
  }
}
