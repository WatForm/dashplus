package ca.uwaterloo.watform.evaluation;

import static ca.uwaterloo.watform.evaluation.EvaluatorBinaryArrowMultiplicityTest.*;
import static ca.uwaterloo.watform.evaluation.ThreeVal.*;
import static org.junit.jupiter.api.Assertions.*;

import ca.uwaterloo.watform.alloyinterface.Instance;
import org.junit.jupiter.api.Test;

class EvaluatorDeclarationGroupTest {
  @Test
  void sharedNamesSeeTheOuterBoundThroughoutCandidateSelection() {
    String group = "let x = 0 + 1 | some x, y: x -> one 2 | ";
    assertFormula(TRUE, group + "x = y and y = ((0 + 1) -> 2)");
    assertFormula(FALSE, group + "y = (0 -> 2)");
  }

  @Test
  void sequentialBoundSeesTheNewRelation() {
    String groups = "let x = 0 + 1 | some x: x -> one 2, y: x | ";
    assertFormula(TRUE, groups + "x = ((0 + 1) -> 2) and y = (0 -> 2)");
    assertFormula(FALSE, groups + "y = (0 -> 1)");
  }

  @Test
  void disjointnessChecksEveryEarlierRelationAndAllowsEmptyBindings() {
    assertFormula(FALSE, "some disj r, s: 0 -> one 1 | 0 = 0");
    assertFormula(TRUE, "one disj r, s: 0 -> one (1 + 2) | r = (0 -> 2)");
    assertFormula(FALSE, "some disj r, s, t: 0 -> one (1 + 2) | 0 = 0");
    assertFormula(TRUE, "some disj r, s: 0 -> lone 1 | no r and no s");
    // Distinct eligible functions can still share a tuple.
    assertFormula(FALSE, "some disj r, s: (0 + 1) -> one (2 + 3) | r != s and (0 -> 2) in r & s");
  }

  @Test
  void domainSideDisjointnessFailsExplicitly() {
    var model = resolved("some r, s: disj (0 -> one 1) | r = s");
    var error = assertThrows(AlloyEvaluatorError.class,
        () -> model.allConstraints().getFirst().accept(evaluator(model)));
    assertTrue(error.getMessage().contains("'disj' on a declaration domain"));
  }

  @Test
  void nestedGroupsRestoreOuterNamesOnSuccessAndUnwindAfterFailure() {
    String nested = "some x, y: 0 -> one 1 | some x, z: x | x = y and z = y";
    var model = model(
        "fact { let x = 3 | (" + nested + ") and x = 3 } "
            + "fact { some x, y: 0 -> one 1 | some x, z: x | (1 fun/div 0) = 1 }");
    model.resolve();
    String xml = "<alloy><instance bitwidth=\"4\" maxseq=\"4\"><sig label=\"univ\" ID=\"0\""
        + " builtin=\"yes\"/></instance></alloy>";
    var table = new EvaluationTable(new Instance(xml), model);
    var evaluator = new FormulaEvaluator(table, false);
    var formulas = model.allConstraints();
    assertEquals(TRUE, formulas.getFirst().accept(evaluator));
    assertThrows(AlloyEvaluatorImplError.class, table::popStackFrame);
    assertThrows(AlloyEvaluatorError.class, () -> formulas.getLast().accept(evaluator));
    assertThrows(AlloyEvaluatorImplError.class, table::popStackFrame);
    assertEquals(TRUE, formulas.getFirst().accept(evaluator));
  }
}
