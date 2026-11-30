package ca.uwaterloo.watform.evaluation;

import static ca.uwaterloo.watform.evaluation.EvaluatorBinaryArrowMultiplicityTest.*;
import static ca.uwaterloo.watform.evaluation.ThreeVal.*;
import static org.junit.jupiter.api.Assertions.*;

import ca.uwaterloo.watform.alloyast.expr.misc.AlloyDecl;
import ca.uwaterloo.watform.alloymodel.Qname;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class EvaluatorDirectPredicateRunTest {
  @Test
  void namedRunsEnforceGroupedDomainsAndExplicitCallsKeepPositionalArguments() {
    var model = model("""
        pred equal[disj x, y: one 0] { x = y }
        pred emptyImage[r: 0 -> one 1] { no r }
        pred ordered[disj x, y: one (0 + 1), r: x -> one y] { r = (0 -> 1) }
        fun first[disj x, y: one (0 + 1)]: Int { x }
        run equal
        run { equal[0, 0] }
        run emptyImage
        run { emptyImage[none -> none] }
        run ordered
        run { ordered[1, 0, 0 -> 1] }
        run { first[1, 0] = 1 and first[1, 1] = 1 }
        """);
    model.resolve();
    var expected = List.of(FALSE, TRUE, FALSE, TRUE, TRUE, TRUE, TRUE);
    for (int i = 0; i < expected.size(); i++)
      assertEquals(expected.get(i), model.getCmdFormula(i).accept(evaluator(model)));
    var name = Qname.thisQname("ordered");
    assertEquals(3, model.numArgs(name));
    assertEquals(
        List.of(Optional.of(1), Optional.of(1), Optional.of(2)), model.predFunArgArities(name));
    assertEquals(
        List.of("x", "y", "r"), model.predFunArgDecls(name).stream().map(AlloyDecl::getName).toList());
    assertEquals(List.of(2, 1), model.predFunArgGroups(name).stream().map(d -> d.qnames.size()).toList());
  }

  @Test
  void retainedAndFreshWrappersSurviveRepeatedResolutionAndLateCommands() {
    var original = model("pred p[disj r, s: 0 -> one 1] { r = s } run p");
    original.resolve();
    var retained = original.getCmdFormula(0);
    var copy = original.copy();
    var additions = model("""
        pred q[disj r, s: 0 -> one (1 + 2)] { r != s }
        run q
        run { p[0 -> 1, 0 -> 1] }
        """);
    additions.allPredParas().forEach(copy::addPara);
    additions.allCmdParas().forEach(copy::addPara);
    for (int pass = 0; pass < 2; pass++) {
      for (var model : List.of(original, copy)) {
        model.resolve();
        var evaluator = evaluator(model);
        assertEquals(FALSE, retained.accept(evaluator));
        assertEquals(FALSE, model.getCmdFormula(0).accept(evaluator));
      }
      assertEquals(1, original.getNumCmds());
      assertEquals(TRUE, copy.getCmdFormula(1).accept(evaluator(copy)));
      assertEquals(TRUE, copy.getCmdFormula(2).accept(evaluator(copy)));
    }
  }
}
