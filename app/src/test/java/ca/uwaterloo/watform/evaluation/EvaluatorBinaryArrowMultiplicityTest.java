package ca.uwaterloo.watform.evaluation;

import static ca.uwaterloo.watform.evaluation.ThreeVal.*;
import static ca.uwaterloo.watform.parser.AlloyParser.alloyParseFromCharStream;
import static ca.uwaterloo.watform.parser.AlloyParser.parseExpr;
import static org.junit.jupiter.api.Assertions.*;

import antlr.generated.DashLexer;
import ca.uwaterloo.watform.alloyast.expr.AlloyExpr;
import ca.uwaterloo.watform.alloyast.expr.binary.AlloyArrowExpr;
import ca.uwaterloo.watform.alloyast.expr.binary.AlloyCmpExpr;
import ca.uwaterloo.watform.alloyast.expr.misc.AlloyDecl;
import ca.uwaterloo.watform.alloyast.expr.misc.AlloyLetExpr;
import ca.uwaterloo.watform.alloyast.expr.var.AlloyQnameExpr;
import ca.uwaterloo.watform.alloyexprvisitor.CollectExprVis;
import ca.uwaterloo.watform.alloyinterface.Instance;
import ca.uwaterloo.watform.alloymodel.AlloyModel;
import ca.uwaterloo.watform.alloymodel.AlloyModelError;
import ca.uwaterloo.watform.alloymodel.Qname;
import edu.mit.csail.sdg.alloy4.A4Reporter;
import edu.mit.csail.sdg.parser.CompUtil;
import edu.mit.csail.sdg.translator.A4Options;
import edu.mit.csail.sdg.translator.TranslateAlloyToKodkod;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.antlr.v4.runtime.CharStreams;
import org.junit.jupiter.api.Test;

class EvaluatorBinaryArrowMultiplicityTest {
  private static AlloyModel model(String source) {
    return new AlloyModel(
        alloyParseFromCharStream(CharStreams.fromString(source), "binary-arrow.als"));
  }

  private static FormulaEvaluator evaluator(AlloyModel model) {
    String xml =
        "<alloy><instance bitwidth=\"4\" maxseq=\"4\"><sig label=\"univ\" ID=\"0\""
            + " builtin=\"yes\"/></instance></alloy>";
    return new FormulaEvaluator(new EvaluationTable(new Instance(xml), model), false);
  }

  private static AlloyModel resolved(String expression) {
    AlloyModel model = model("fact { " + expression + " }");
    model.resolve();
    return model;
  }

  private static void assertFormula(ThreeVal expected, String expression) {
    AlloyModel model = resolved(expression);
    assertEquals(expected, model.allConstraints().getFirst().accept(evaluator(model)), expression);
  }

  @Test
  void allSixteenPairsAgreeWithNativeAlloyForSixRelations() throws Exception {
    var nativeModel = CompUtil.parseEverything_fromString(A4Reporter.NOP, "run {} for 4 Int");
    var solution =
        TranslateAlloyToKodkod.execute_command(
            A4Reporter.NOP,
            nativeModel.getAllReachableSigs(),
            nativeModel.getAllCommands().getFirst(),
            new A4Options());
    assertTrue(solution.satisfiable());
    String[] relations = {
      "none -> none",
      "0 -> 2",
      "0 -> 2 + 1 -> 3",
      "0 -> (2 + 3)",
      "(0 + 1) -> 2",
      "(0 + 1) -> (2 + 3)"
    };
    for (String left : List.of("set", "lone", "one", "some")) {
      for (String right : List.of("set", "lone", "one", "some")) {
        for (String relation : relations) {
          String expression = "(" + relation + ") in (0 + 1) " + left + " -> " + right + " (2 + 3)";
          boolean expected =
              (Boolean)
                  solution.eval(CompUtil.parseOneExpression_fromString(nativeModel, expression));
          AlloyModel model = resolved(expression);
          AlloyExpr lowered = model.allConstraints().getFirst();
          assertEquals(expected ? TRUE : FALSE, lowered.accept(evaluator(model)), expression);
          // This numeric fixture has no user names: rename internal helpers only for native export.
          String nativeFormula =
              lowered.toString().replaceAll("<sm:(image|preimage):([0-9]+)>", "native_$1_$2");
          assertEquals(
              expected,
              solution.eval(CompUtil.parseOneExpression_fromString(nativeModel, nativeFormula)),
              lowered.toString());
          assertFormula(
              expected ? FALSE : TRUE,
              "(" + relation + ") not in (0 + 1) " + left + " -> " + right + " (2 + 3)");
        }
      }
    }
  }

  @Test
  void missingImagesAndPreimagesAreCheckedOverTheFullBounds() {
    for (String multiplicity : List.of("one", "some")) {
      assertFormula(FALSE, "(0 -> 2) in (0 + 1) -> " + multiplicity + " (2 + 3)");
      assertFormula(FALSE, "(0 -> 2) in (0 + 1) " + multiplicity + " -> (2 + 3)");
      assertFormula(TRUE, "(0 -> 2) not in (0 + 1) -> " + multiplicity + " (2 + 3)");
    }
    assertFormula(TRUE, "(0 -> 2 + 1 -> 3) in (0 + 1) one -> one (2 + 3)");
    assertFormula(FALSE, "(0 -> 2 + 1 -> 2) in (0 + 1) one -> (2 + 3)");
    assertFormula(FALSE, "(0 -> 2 + 0 -> 3) in 0 -> one (2 + 3)");
  }

  @Test
  void subsetMembershipStillRejectsTuplesOutsideTheProduct() {
    assertFormula(FALSE, "(0 -> 2 + 1 -> 3 + 4 -> 5) in (0 + 1) one -> one (2 + 3)");
    assertFormula(TRUE, "(0 -> 2 + 1 -> 3 + 4 -> 5) not in (0 + 1) one -> one (2 + 3)");
  }

  @Test
  void emptyOperandsDistinguishVacuousAndImpossibleMappings() {
    for (String multiplicity : List.of("one", "some")) {
      assertFormula(TRUE, "(none -> none) in none -> " + multiplicity + " (2 + 3)");
      assertFormula(FALSE, "(none -> none) in 0 -> " + multiplicity + " none");
      assertFormula(TRUE, "(none -> none) in (0 + 1) " + multiplicity + " -> none");
      assertFormula(FALSE, "(none -> none) in none " + multiplicity + " -> 0");
    }
    assertFormula(TRUE, "(none -> none) in none one -> one none");
    assertFormula(TRUE, "(none -> none) in 0 lone -> lone none");
  }

  @Test
  void generatedHelpersDoNotCaptureOuterVariablesOrCallableNames() {
    assertFormula(FALSE, "let sm_image_0 = 0 | (sm_image_0 -> 2) in (0 + 1) -> one 2");
    assertFormula(FALSE, "let sm_preimage_0 = 2 | (0 -> sm_preimage_0) in 0 one -> (2 + 3)");
    AlloyModel model =
        model("fun sm_image_0: Int { 0 } fact { (sm_image_0 -> 2) not in (0 + 1) -> one 2 }");
    model.resolve();
    assertEquals(TRUE, model.allConstraints().getFirst().accept(evaluator(model)));
  }

  @Test
  void helperNamesCannotBeSpelledAsSourceIdentifiers() {
    AlloyModel model = resolved("(0 -> 2) in 0 one -> one 2");
    var names =
        new CollectExprVis<String>(
                e -> e instanceof AlloyDecl declaration ? Set.of(declaration.getName()) : Set.of())
            .visit(model.allConstraints().getFirst());
    assertEquals(2, names.size());
    for (String name : names) {
      var tokens = new DashLexer(CharStreams.fromString(name)).getAllTokens();
      assertFalse(tokens.size() == 1 && tokens.getFirst().getType() == DashLexer.ID, name);
    }
  }

  @Test
  void collisionChecksStillProtectProgrammaticInternalShapedBindings() {
    for (boolean image : List.of(false, true)) {
      AlloyQnameExpr name = new AlloyQnameExpr(image ? "<sm:image:0>" : "<sm:preimage:0>");
      AlloyExpr relation =
          new AlloyArrowExpr(image ? name : parseExpr("0"), image ? parseExpr("2") : name);
      AlloyExpr bound = parseExpr(image ? "(0 + 1) -> one 2" : "0 one -> (2 + 3)");
      AlloyExpr comparison = new AlloyCmpExpr(relation, false, AlloyCmpExpr.Comp.IN, bound);
      AlloyExpr expression =
          new AlloyLetExpr(
              List.of(new AlloyLetExpr.AlloyLetAsn(name, parseExpr(image ? "0" : "2"))),
              comparison);
      AlloyModel model = model("");
      model.createConstraint("this", expression);
      model.resolve();
      assertEquals(FALSE, model.allConstraints().getFirst().accept(evaluator(model)));
    }
  }

  @Test
  void helperLikeCallablesCanReferBackBeforeOrAfterInitialResolution() {
    for (boolean image : List.of(false, true)) {
      String bound = image ? "0 -> one 2" : "0 one -> 2";
      String callable = image ? "sm_image_0" : "sm_preimage_0";
      for (boolean resolveBeforeCopy : List.of(false, true)) {
        AlloyModel original = model("pred p { (0 -> 2) in " + bound + " }");
        if (resolveBeforeCopy) original.resolve();
        AlloyModel copy = original.copy();
        model("fun " + callable + ": Int { p => 0 else 1 }").allFunParas().forEach(copy::addPara);
        for (int pass = 0; pass < 3; pass++) {
          assertDoesNotThrow(copy::resolve);
          assertDoesNotThrow(original::resolve);
          assertEquals(TRUE, copy.predFunBody(Qname.thisQname("p")).accept(evaluator(copy)));
        }
      }
    }
  }

  @Test
  void ordinaryUnaryMultiplicityCanWrapABinaryArrowBound() {
    assertFormula(FALSE, "(0 -> 2) in (one ((0 + 1) -> one (2 + 3)))");
    assertFormula(TRUE, "(0 -> 2) not in (one ((0 + 1) -> one (2 + 3)))");
    assertFormula(TRUE, "(0 -> 2) in (one (0 -> one (2 + 3)))");
  }

  @Test
  void overflowUsesExistingSubsetSliceAndQuantifierSemantics() {
    assertFormula(UNKNOWN, "(0 -> 8) in 0 -> one 8");
    assertFormula(FALSE, "(none -> none) in 0 -> one 8");
    assertFormula(TRUE, "(none -> none) in none -> one 8");
  }

  @Test
  void nestedAndTupleOperandMultiplicityChecksRemainExplicitlyUnsupported() {
    for (String expression :
        List.of(
            "(0 -> 1 -> 2) in 0 -> (1 -> one 2)",
            "(0 -> 1 -> 2) in (0 -> 1) -> one 2",
            "(0 -> 1 -> 2) in 0 one -> (1 -> 2)",
            "(0 -> 1) in (0 -> 1) one -> (2 . 3)",
            "(0 -> 1) in (2 . 3) -> one (0 -> 1)")) {
      AlloyModel model = model("fact { " + expression + " }");
      var error = assertThrows(AlloyModelError.class, model::resolve);
      assertTrue(error.getMessage().contains("unary arrow operands"));
    }
    assertFormula(TRUE, "(0 -> 1 -> 2) in 0 -> 1 -> 2");
  }

  private static List<AlloyExpr> expressions(AlloyModel model) {
    List<AlloyExpr> expressions = new ArrayList<>(model.allConstraints());
    expressions.add(model.predFunBody(Qname.thisQname("p")));
    for (int i = 0; i < model.getNumCmds(); i++) expressions.add(model.getCmdFormula(i));
    return expressions;
  }

  @Test
  void helpersSurviveRepeatedResolutionCopyingAndLateNames() {
    AlloyModel original =
        model(
            """
            pred p { (0 -> 2 + 1 -> 3) in (0 + 1) one -> one (2 + 3) }
            fact { (0 -> 2) not in (0 + 1) -> one (2 + 3) }
            assert a { (0 -> 2) not in (0 + 1) -> one (2 + 3) }
            run { (0 -> 2) not in (0 + 1) -> one (2 + 3) }
            run p
            check a
            """);
    String source = original.toString();
    original.resolve();
    List<String> snapshot = expressions(original).stream().map(Object::toString).toList();
    AlloyModel copy = original.copy();
    AlloyModel additions =
        model("fun sm_image_0: Int { 0 } fact { (sm_image_0 -> 2) not in (0 + 1) -> one 2 }");
    additions.allFunParas().forEach(copy::addPara);
    copy.addFact("late", additions.allFactParas().getFirst().block.exprs);
    for (int pass = 0; pass < 3; pass++) {
      original.resolve();
      copy.resolve();
      assertEquals(source, original.toString());
      assertEquals(snapshot, expressions(original).stream().map(Object::toString).toList());
      for (AlloyModel model : List.of(original, copy)) {
        for (AlloyExpr expression : expressions(model))
          assertEquals(TRUE, expression.accept(evaluator(model)));
      }
    }
  }
}
