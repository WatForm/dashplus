package ca.uwaterloo.watform.evaluation;

import static ca.uwaterloo.watform.evaluation.EvaluatorBinaryArrowMultiplicityTest.*;
import static ca.uwaterloo.watform.evaluation.ThreeVal.*;
import static ca.uwaterloo.watform.utils.GeneralUtil.*;
import static org.junit.jupiter.api.Assertions.*;

import ca.uwaterloo.watform.alloyast.expr.AlloyExpr;
import ca.uwaterloo.watform.alloyast.expr.misc.AlloyQuantificationExpr;
import ca.uwaterloo.watform.alloyexprvisitor.CollectExprVis;
import ca.uwaterloo.watform.alloyexprvisitor.ReplaceExprVis;
import ca.uwaterloo.watform.alloymodel.AlloyModel;
import ca.uwaterloo.watform.alloymodel.Qname;
import edu.mit.csail.sdg.alloy4.A4Reporter;
import edu.mit.csail.sdg.parser.CompUtil;
import edu.mit.csail.sdg.translator.A4Options;
import edu.mit.csail.sdg.translator.TranslateAlloyToKodkod;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

class EvaluatorNestedArrowMultiplicityTest {
  @Test
  void unconstrainedBranchesAddNoHelpersEvenWithUnknownDomains() {
    for (String expression :
        List.of(
            "(none -> none) in 8 -> 2",
            "(none -> none -> none) in 0 -> (8 -> 2)",
            "(none -> none -> none) in (0 -> 8) -> 2")) {
      AlloyModel model = resolved(expression);
      AlloyExpr formula = model.allConstraints().getFirst();
      var helpers =
          new CollectExprVis<AlloyExpr>(
                  e -> e instanceof AlloyQuantificationExpr ? Set.of(e) : Set.of())
              .visit(formula);
      assertTrue(helpers.isEmpty(), formula.toString());
      assertEquals(TRUE, formula.accept(evaluator(model)), expression);
    }
    // The real nested check is vacuously true because its inner left domain is empty.
    assertFormula(TRUE, "(none -> none -> none) in (none -> one 0) -> 8");
  }

  @Test
  void nestedSlicesPreserveEveryPrefixAndSuffixColumn() {
    assertFormula(TRUE, "(0 -> 1 -> 2) in 0 -> (1 -> one (2 + 3))");
    assertFormula(FALSE, "(0 -> 1 -> 2) in (0 + 4) -> (1 -> one (2 + 3))");
    assertFormula(TRUE, "(0 -> 1 -> 2) in ((0 + 3) one -> 1) -> 2");
    assertFormula(FALSE, "(0 -> 1 -> 2) in ((0 + 3) one -> 1) -> (2 + 4)");
    assertFormula(FALSE, "(0 -> 1 -> 2) in (0 one -> 1) -> (2 + 3)");
    // One nested image per (outer prefix, inner left tuple, outer suffix).
    String bound = "(0 + 1) -> ((2 -> one (3 + 4)) -> (5 + 6))";
    String valid = "((0 + 1) -> 2 -> 3 -> (5 + 6))";
    assertFormula(TRUE, valid + " in " + bound);
    assertFormula(FALSE, "(0 -> 2 -> 3 -> 5) in " + bound);
    assertFormula(FALSE, "(" + valid + " + 0 -> 2 -> 4 -> 5) in " + bound);
    assertFormula(TRUE, "(none -> none -> none) in none -> (1 -> one 2)");
    assertFormula(FALSE, "(none -> none -> none) in 0 -> (1 -> some none)");
  }

  @Test
  void helpersBindWholeTuplesOnEitherSide() {
    assertFormula(TRUE, "(0 -> 1 -> 2 + 1 -> 0 -> 3) in ((0 -> 1) + (1 -> 0)) -> one (2 + 3)");
    assertFormula(FALSE, "(0 -> 1 -> 2) in ((0 -> 1) + (1 -> 0)) -> some (2 + 3)");
    assertFormula(TRUE, "(2 -> 0 -> 1 + 3 -> 1 -> 0) in (2 + 3) one -> ((0 -> 1) + (1 -> 0))");
    assertFormula(FALSE, "(2 -> 0 -> 1) in (2 + 3) some -> ((0 -> 1) + (1 -> 0))");
    assertFormula(TRUE, "(0 -> 1 -> 2 -> 3) in (0 -> 1) one -> one (2 -> 3)");
  }

  @Test
  void operandGuardsExcludeIneligibleSingletonTuples() {
    String relation = "(0 -> 2 -> 4 + 0 -> 3 -> 5 + 1 -> 2 -> 4 + 1 -> 3 -> 5)";
    String bound = "(0 + 1) one -> ((2 + 3) lone -> some (4 + 5))";
    assertFormula(TRUE, relation + " in " + bound);
    assertFormula(FALSE, relation + " not in " + bound);
    assertFormula(FALSE, relation + " in (0 + 1) one -> ((2 + 3) -> (4 + 5))");
    // Mirrors the guard onto the left operand.
    assertFormula(
        TRUE,
        "(4 -> 2 -> 0 + 5 -> 3 -> 0 + 4 -> 2 -> 1 + 5 -> 3 -> 1) in "
            + "((4 + 5) some -> lone (2 + 3)) -> one (0 + 1)");
  }

  @Test
  void nestedBoundsAgreeWithNativeAlloy() throws Exception {
    var nativeModel = CompUtil.parseEverything_fromString(A4Reporter.NOP, "run {} for 4 Int");
    var solution =
        TranslateAlloyToKodkod.execute_command(
            A4Reporter.NOP,
            nativeModel.getAllReachableSigs(),
            nativeModel.getAllCommands().getFirst(),
            new A4Options());
    assertTrue(solution.satisfiable());
    List<String> bounds =
        List.of(
            "(0 + 1) one -> ((2 + 3) lone -> some (4 + 5))",
            "(0 + 1) lone -> ((2 + 3) -> one (4 + 5))",
            "((0 + 1) some -> lone (2 + 3)) -> one (4 + 5)",
            "((0 + 1) one -> (2 + 3)) -> some (4 + 5)",
            "((0 -> 2) + (1 -> 3)) -> one (4 + 5)",
            "(0 + 1) one -> ((2 -> 4) + (3 -> 5))");
    for (String bound : bounds) {
      for (int mask : new int[] {0, 1, 3, 15, 51, 85, 102, 153, 170, 204, 240, 255}) {
        StringBuilder relation = new StringBuilder("none -> none -> none");
        for (int tuple = 0; tuple < 8; tuple++) {
          if ((mask & (1 << tuple)) != 0)
            relation
                .append(" + ")
                .append((tuple >> 2) & 1)
                .append(" -> ")
                .append(2 + ((tuple >> 1) & 1))
                .append(" -> ")
                .append(4 + (tuple & 1));
        }
        String expression = "(" + relation + ") in " + bound;
        boolean expected =
            (Boolean)
                solution.eval(CompUtil.parseOneExpression_fromString(nativeModel, expression));
        assertFormula(expected ? TRUE : FALSE, expression);
        assertFormula(expected ? FALSE : TRUE, "(" + relation + ") not in " + bound);
      }
    }
  }

  @Test
  void fourColumnSlicesAgreeWithNativeAlloy() throws Exception {
    var nativeModel = CompUtil.parseEverything_fromString(A4Reporter.NOP, "run {} for 4 Int");
    var solution =
        TranslateAlloyToKodkod.execute_command(
            A4Reporter.NOP,
            nativeModel.getAllReachableSigs(),
            nativeModel.getAllCommands().getFirst(),
            new A4Options());
    for (String bound :
        List.of(
            "(0 + 1) -> ((2 -> one (3 + 4)) -> (5 + 6))",
            "((0 + 1) -> one 2) -> ((3 + 4) one -> (5 + 6))",
            "((0 -> 2) + (1 -> 2)) one -> one ((3 -> 5) + (4 -> 6))")) {
      for (String relation :
          List.of(
              "none -> none -> none -> none",
              "0 -> 2 -> 3 -> 5",
              "(0 + 1) -> 2 -> 3 -> (5 + 6)",
              "((0 + 1) -> 2 -> 3 -> (5 + 6)) + 0 -> 2 -> 4 -> 5",
              "0 -> 2 -> 3 -> 5 + 1 -> 2 -> 4 -> 6")) {
        String expression = "(" + relation + ") in " + bound;
        boolean expected =
            (Boolean)
                solution.eval(CompUtil.parseOneExpression_fromString(nativeModel, expression));
        assertFormula(expected ? TRUE : FALSE, expression);
        assertFormula(expected ? FALSE : TRUE, "(" + relation + ") not in " + bound);
      }
    }
  }

  private static List<AlloyExpr> expressions(AlloyModel model) {
    List<AlloyExpr> expressions =
        newListWithOneMore(model.allConstraints(), model.predFunBody(Qname.thisQname("p")));
    for (int i = 0; i < model.getNumCmds(); i++) expressions.add(model.getCmdFormula(i));
    return expressions;
  }

  @Test
  void tupleHelpersSurviveEveryRevisitedEntryPointAndRebuilding() {
    String formula = "(0 -> 1 -> 2 -> 3) in (0 -> 1) one -> one (2 -> 3)";
    AlloyModel original =
        model(
            "pred p { "
                + formula
                + " } fact { "
                + formula
                + " } assert a { "
                + formula
                + " } run { "
                + formula
                + " } run p check a");
    String source = original.toString();
    original.resolve();
    var snapshot = expressions(original).stream().map(Object::toString).toList();
    AlloyModel copy = original.copy();
    model("fun sm_image_0: Int { p => 0 else 1 }").allFunParas().forEach(copy::addPara);
    for (int pass = 0; pass < 3; pass++) {
      for (AlloyModel current : List.of(original, copy)) {
        current.resolve();
        for (AlloyExpr expression : expressions(current)) {
          assertEquals(TRUE, expression.accept(evaluator(current)));
          AlloyExpr rebuilt = new ReplaceExprVis(e -> false, e -> e, true).visit(expression);
          // Helpers carry their meaning into a new model; named-run calls still need p.
          AlloyModel other = model("pred p { " + formula + " }");
          other.createConstraint("this", rebuilt);
          other.resolve();
          assertEquals(TRUE, other.allConstraints().getFirst().accept(evaluator(other)));
        }
      }
      assertEquals(source, original.toString());
      assertEquals(snapshot, expressions(original).stream().map(Object::toString).toList());
    }
  }
}
