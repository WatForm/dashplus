package ca.uwaterloo.watform.alloymodel;

import static ca.uwaterloo.watform.alloyast.AlloyQtEnum.ONE;
import static ca.uwaterloo.watform.alloyast.AlloyQtEnum.SET;
import static ca.uwaterloo.watform.parser.AlloyParser.alloyParseFromCharStream;
import static ca.uwaterloo.watform.parser.AlloyParser.parseExpr;
import static org.junit.jupiter.api.Assertions.*;

import ca.uwaterloo.watform.alloyast.AlloyQtEnum;
import ca.uwaterloo.watform.alloyast.expr.misc.AlloyQuantificationExpr;
import ca.uwaterloo.watform.alloyast.paragraph.sig.AlloySigPara;
import java.util.List;
import org.antlr.v4.runtime.CharStreams;
import org.junit.jupiter.api.Test;

/** Contracts retained while multiplicity resolution is recreated in stages. */
public class ResolutionBaselineTest {
  private static AlloyModel model(String source) {
    return new AlloyModel(
        alloyParseFromCharStream(CharStreams.fromString(source), "resolution-baseline.als"));
  }

  private static AlloyQuantificationExpr quantification(String source) {
    AlloyModel model = model("");
    model.createConstraint("this", parseExpr(source));
    model.resolve();
    return assertInstanceOf(AlloyQuantificationExpr.class, model.allConstraints().getFirst());
  }

  @Test
  public void booleanDeclarationsDefaultToOneForAtomsAndSetForRelations() {
    assertEquals(ONE, quantification("some x: 0 + 1 | some x").decls.getFirst().mul.orElseThrow());
    assertEquals(SET, quantification("some r: 0 -> 1 | some r").decls.getFirst().mul.orElseThrow());
    for (AlloyQtEnum multiplicity : List.of(ONE, SET, AlloyQtEnum.LONE, AlloyQtEnum.SOME)) {
      assertEquals(
          multiplicity,
          quantification("some x: " + multiplicity + " (0 + 1) | some x")
              .decls.getFirst().mul.orElseThrow());
    }
  }

  @Test
  public void resolutionPreservesSharedAndSequentialDeclarationGroups() {
    var shared = quantification("some disj x, y: 0 + 1 | x != y");
    assertEquals(1, shared.decls.size());
    assertEquals(2, shared.decls.getFirst().qnames.size());
    assertTrue(shared.decls.getFirst().isDisj1);
    var sequential = quantification("some x: 0 + 1, y: x | x = y");
    assertEquals(2, sequential.decls.size());
    assertEquals("x", sequential.decls.get(1).expr.toString());
  }

  @Test
  public void repeatedResolutionKeepsSourceAndResolvedFactMeaning() {
    AlloyModel model = model("""
        sig A { f: lone A, r: A -> one A }
        pred p[x: A] { some x }
        fun id[x: A]: one A { x }
        fact { some A }
        assert present { some A }
        run p for 3
        check present for 3
        """);
    String source = model.toString();
    model.resolve();
    List<String> constraints = model.allConstraints().stream().map(Object::toString).toList();
    model.resolve();
    assertEquals(source, model.toString());
    assertEquals(constraints, model.allConstraints().stream().map(Object::toString).toList());
    assertEquals(2, model.getNumCmds());
  }

  @Test
  public void additiveParagraphsAndSemanticFactsAreResolvedAfterInitialUse() {
    AlloyModel model = model("sig A {} fact { some A }");
    model.resolve();
    // Use the public paragraph APIs, as downstream translators do.
    AlloyModel additions = model("""
        sig B { f: lone A }
        pred p[x: B] { some x }
        fun id[x: B]: B { x }
        fact { some B }
        assert present { some B }
        run p for 3
        check present for 3
        """);
    additions.allSigParas().forEach(model::addPara);
    additions.allPredParas().forEach(model::addPara);
    additions.allFunParas().forEach(model::addPara);
    additions.allFactParas().forEach(model::addPara);
    additions.allAssertParas().forEach(model::addPara);
    additions.allCmdParas().forEach(model::addPara);
    model.createConstraint("this", parseExpr("some B"));
    model.resolve();
    int count = model.allConstraints().size();
    assertEquals(4, count); // Original fact, new field bound, new fact, semantic-only fact.
    model.resolve();
    assertEquals(count, model.allConstraints().size());
    assertTrue(model.allSigs().contains("this/B"));
    assertEquals(2, model.getNumCmds());
    assertNotNull(model.getCmdFormula(0));
    assertNotNull(model.getCmdFormula(1));
  }

  @Test
  public void copiesKeepPendingFactsAndSeparateParagraphAndConstraintContainers() {
    for (boolean resolveBeforeCopy : List.of(false, true)) {
      AlloyModel original = model("sig A {} fact { some A }");
      String source = original.toString();
      if (resolveBeforeCopy) original.resolve();
      AlloyModel copy = original.copy();
      AlloySigPara added = model("sig B {}").allSigParas().getFirst();
      copy.addPara(added);
      copy.addFact("added", parseExpr("some B"));
      copy.resolve();
      original.resolve();
      assertEquals(source, original.toString());
      assertFalse(original.allSigs().contains("this/B"));
      assertEquals(1, original.allConstraints().size());
      assertEquals(2, copy.allConstraints().size());
      assertTrue(copy.allSigs().contains("this/B"));
    }
  }
}
