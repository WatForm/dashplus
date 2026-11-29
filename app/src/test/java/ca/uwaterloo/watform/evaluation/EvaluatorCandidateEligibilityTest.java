package ca.uwaterloo.watform.evaluation;

import static ca.uwaterloo.watform.evaluation.EvaluatorBinaryArrowMultiplicityTest.*;
import static ca.uwaterloo.watform.evaluation.ThreeVal.*;
import static org.junit.jupiter.api.Assertions.*;

import ca.uwaterloo.watform.alloyast.expr.binary.AlloyIntersExpr;
import ca.uwaterloo.watform.alloyast.expr.unary.AlloyQtExpr;
import ca.uwaterloo.watform.alloyinterface.Instance;
import java.util.List;
import org.junit.jupiter.api.Test;

class EvaluatorCandidateEligibilityTest {
  private static void checkCounts(String bound, String body, ThreeVal... expected) {
    var quantifiers = List.of("all", "some", "no", "one", "lone");
    for (int i = 0; i < quantifiers.size(); i++) {
      assertFormula(expected[i], quantifiers.get(i) + " r: " + bound + " | " + body);
    }
  }

  @Test
  void onlyEligibleCandidatesReachTheBodyOrCount() {
    checkCounts("0 -> one none", "(1 fun/div 0) = 1", TRUE, FALSE, TRUE, FALSE, TRUE);
    checkCounts("0 -> one 1", "some r or (1 fun/div 0) = 1", TRUE, TRUE, FALSE, TRUE, TRUE);
    checkCounts("0 -> one 1", "no r", FALSE, FALSE, TRUE, FALSE, TRUE);
    checkCounts("0 -> one (1 + 2)", "some r", TRUE, TRUE, FALSE, FALSE, FALSE);
    checkCounts("0 -> one (1 + 2)", "no r", FALSE, FALSE, TRUE, FALSE, TRUE);
  }

  @Test
  void uncertainEligibilitySkipsTheBodyUnlessAnotherCandidateSettlesTheQuantifier() {
    checkCounts("0 -> one 8", "0 = 0", UNKNOWN, UNKNOWN, UNKNOWN, UNKNOWN, UNKNOWN);
    checkCounts("0 -> one 8", "0 = 1", UNKNOWN, UNKNOWN, UNKNOWN, UNKNOWN, UNKNOWN);
    checkCounts("0 -> one 8", "(1 fun/div 0) = 1", UNKNOWN, UNKNOWN, UNKNOWN, UNKNOWN, UNKNOWN);
    checkCounts("0 -> one (8 + 1 + 2)", "some r", UNKNOWN, TRUE, FALSE, FALSE, FALSE);
    assertFormula(FALSE, "all r: 0 -> one (8 + 1) | no r");
  }

  @Test
  void eligibleAssignmentsWithOverflowEstablishExistenceButLeaveExactCountsUncertain() {
    String declaration = " x: 8, r: 0 -> one 1 | some r";
    assertFormula(TRUE, "some" + declaration);
    assertFormula(FALSE, "no" + declaration);
    assertFormula(UNKNOWN, "one" + declaration);
    assertFormula(UNKNOWN, "lone" + declaration);
  }

  @Test
  void decisiveCandidatesSkipLaterThrowingBodies() {
    String first = "r = 0 -> 1";
    String fail = "(1 fun/div 0) = 1";
    assertFormula(TRUE, "some r: 0 -> one (1 + 2) | " + first + " or " + fail);
    assertFormula(FALSE, "all r: 0 -> one (1 + 2) | not (" + first + ") and " + fail);
    assertFormula(FALSE, "no r: 0 -> one (1 + 2) | " + first + " or " + fail);
    for (String quantifier : List.of("one", "lone")) {
      assertFormula(FALSE, quantifier + " r: 0 -> one (1 + 2 + 3) | r != 0 -> 3 or " + fail);
    }
  }

  @Test
  void exceptionsRestoreCandidateHelperAndUserFrames() {
    var model = resolved("some x: 0, r: x -> one 1 | let y = r | (1 fun/div 0) = 1");
    var table = new EvaluationTable(new Instance(
        "<alloy><instance bitwidth=\"4\" maxseq=\"4\"><sig label=\"univ\" ID=\"0\" builtin=\"yes\"/></instance></alloy>"), model);
    var formula = model.allConstraints().getFirst();
    var evaluator = new FormulaEvaluator(table, false) {
      @Override
      public ThreeVal visit(AlloyQtExpr expression) {
        if (expression.sub instanceof AlloyIntersExpr) throw new IllegalStateException("slice");
        return super.visit(expression);
      }
    };
    assertThrows(IllegalStateException.class, () -> formula.accept(evaluator));
    assertThrows(AlloyEvaluatorImplError.class, table::popStackFrame);
    assertThrows(AlloyEvaluatorError.class, () -> formula.accept(new FormulaEvaluator(table, false)));
    assertThrows(AlloyEvaluatorImplError.class, table::popStackFrame);
    assertEquals(TRUE, resolved("some x: 1 | x = 1").allConstraints().getFirst().accept(evaluator));
  }
}
