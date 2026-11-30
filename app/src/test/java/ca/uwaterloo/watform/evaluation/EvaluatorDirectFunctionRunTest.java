package ca.uwaterloo.watform.evaluation;

import static ca.uwaterloo.watform.evaluation.EvaluatorBinaryArrowMultiplicityTest.*;
import static ca.uwaterloo.watform.evaluation.ThreeVal.*;
import static org.junit.jupiter.api.Assertions.*;

import ca.uwaterloo.watform.alloymodel.Qname;
import java.util.List;
import org.junit.jupiter.api.Test;

class EvaluatorDirectFunctionRunTest {
  private static void checkRun(String bound, String value, ThreeVal expected) {
    var model = model("fun f: " + bound + " { " + value + " } run f run { f = (" + value + ") }");
    model.resolve();
    var evaluator = evaluator(model);
    assertEquals(expected, model.getCmdFormula(0).accept(evaluator), bound + " returning " + value);
    assertEquals(TRUE, model.getCmdFormula(1).accept(evaluator));
  }

  @Test
  void wholeResultCardinalityAndMembershipAreBothRequired() {
    for (String mul : List.of("", "one", "lone", "some", "set")) {
      String bound = mul + " (0 + 1)";
      checkRun(bound, "none", mul.equals("lone") || mul.equals("set") ? TRUE : FALSE);
      checkRun(bound, "0", TRUE);
      checkRun(bound, "0 + 1", mul.equals("some") || mul.equals("set") ? TRUE : FALSE);
      checkRun(bound, "2", FALSE);
    }
  }

  @Test
  void higherArityDefaultAndArrowChecksApplyIndependently() {
    checkRun("0 -> 1", "none -> none", TRUE);
    checkRun("0 -> (1 + 2)", "0 -> (1 + 2)", TRUE);
    checkRun("0 -> one 1", "none -> none", FALSE);
    checkRun("0 -> one (1 + 2)", "0 -> (1 + 2)", FALSE);
    checkRun("(0 + 1) -> one 2", "(0 + 1) -> 2", TRUE);
    checkRun("one ((0 + 1) -> one 2)", "(0 + 1) -> 2", FALSE);
  }

  @Test
  void retainedAndFreshChecksUseTheBoundArgumentsAfterResolveAndCopy() {
    var original = model("""
        fun f[disj x, y: one (0 + 1)]: x -> one y { y -> x }
        fun g[disj x, y: one (0 + 1)]: x -> one y { x -> y }
        fun h: lone 0 { none }
        run f
        run g
        run { f[0, 1] = (1 -> 0) }
        run h
        """);
    String source = original.toString();
    original.resolve();
    var retained = List.of(original.getCmdFormula(0), original.getCmdFormula(1));
    String bound = original.funResultExpr(Qname.thisQname("f")).toString();
    for (var model : List.of(original, original.copy())) {
      for (int pass = 0; pass < 2; pass++) {
        model.resolve();
        var evaluator = evaluator(model);
        for (int i = 0; i < retained.size(); i++) {
          var fresh = model.getCmdFormula(i);
          assertEquals(retained.get(i).toString(), fresh.toString());
          assertEquals(i == 0 ? FALSE : TRUE, retained.get(i).accept(evaluator));
          assertEquals(i == 0 ? FALSE : TRUE, fresh.accept(evaluator));
        }
        assertEquals(TRUE, model.getCmdFormula(2).accept(evaluator));
        assertEquals(TRUE, model.getCmdFormula(3).accept(evaluator));
        assertEquals(bound, model.funResultExpr(Qname.thisQname("f")).toString());
        assertEquals(source, model.toString());
      }
    }
  }
}
