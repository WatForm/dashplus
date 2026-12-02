package ca.uwaterloo.watform.evaluation;

import static ca.uwaterloo.watform.evaluation.EvaluatorBinaryArrowMultiplicityTest.model;
import static ca.uwaterloo.watform.evaluation.ThreeVal.*;
import static ca.uwaterloo.watform.parser.AlloyParser.alloyParse;
import static org.junit.jupiter.api.Assertions.*;

import ca.uwaterloo.watform.alloyast.expr.AlloyExpr;
import ca.uwaterloo.watform.alloyexprvisitor.ReplaceExprVis;
import ca.uwaterloo.watform.alloyinterface.Instance;
import ca.uwaterloo.watform.alloymodel.AlloyModel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class EvaluatorMultiplicityLifecycleTest {
  private static FormulaEvaluator evaluator(AlloyModel model, String extraRelations) {
    var instance = new Instance("""
        <alloy><instance bitwidth="4" maxseq="4">
        <sig label="univ" ID="0" builtin="yes"/>
        <sig label="this/A" ID="1" parentID="0"><atom label="A$0"/></sig>
        %s</instance></alloy>
        """.formatted(extraRelations));
    return new FormulaEvaluator(new EvaluationTable(instance, model), false);
  }

  private static void check(FormulaEvaluator evaluator, AlloyExpr formula, ThreeVal expected) {
    assertEquals(expected, formula.accept(evaluator), formula::toString);
    var rebuilt = new ReplaceExprVis(e -> false, e -> e, true).visit(formula);
    assertEquals(expected, rebuilt.accept(evaluator), rebuilt::toString);
  }

  @Test
  void resolvedCopyAcceptsLateImportAndDeclarations(@TempDir Path directory) throws Exception {
    var original = model("""
        sig A {}
        fact { (A -> A) in A -> one A }
        run { some r: A -> one A | no r }
        """);
    String originalSource = original.toString();
    original.resolve();
    original.resolve();
    var retained = original.getCmdFormula(0);
    check(evaluator(original, ""), retained, FALSE);

    Files.writeString(directory.resolve("relations.als"), """
        module relations[X]
        pred emptyRel[r: X -> one X] { no r }
        fact { all r: X -> one X | some r }
        """);
    Path additionsFile = directory.resolve("additions.als");
    Files.writeString(additionsFile, """
        open relations[A] as lib
        sig B { f: one A }
        fact added { some B.f }
        pred distinct[disj x, y: A] { x = y }
        fun absent: one A { none }
        assert imported { lib/emptyRel[none -> none] }
        run distinct
        run absent
        check imported
        """);
    var additions = new AlloyModel(alloyParse(additionsFile.toString()));
    var copy = original.copy();
    additions.allSigParas().forEach(copy::addPara);
    additions.allImportParas().forEach(copy::addPara);
    additions.allFactParas().forEach(f -> copy.addFact("added", f.block.exprs));
    additions.allPredParas().forEach(copy::addPara);
    additions.allFunParas().forEach(copy::addPara);
    additions.allAssertParas().forEach(copy::addPara);
    additions.allCmdParas().forEach(copy::addPara);

    String copySource = copy.toString();
    String b = "<sig label=\"this/B\" ID=\"2\" parentID=\"0\"><atom label=\"B$0\"/></sig>";
    String field = "<field label=\"f\" ID=\"3\" parentID=\"2\">%s</field>";
    String tuple = "<tuple><atom label=\"B$0\"/><atom label=\"A$0\"/></tuple>";
    for (int pass = 0; pass < 2; pass++) {
      copy.resolve();
      original.resolve();
      assertEquals(originalSource, original.toString());
      assertEquals(copySource, copy.toString());
      assertTrue(original.allImportParas().isEmpty());
      assertEquals(1, original.getNumCmds());
      assertEquals(1, original.allConstraints().size());
      var base = evaluator(original, "");
      check(base, original.allConstraints().getFirst(), TRUE);
      check(base, retained, FALSE);

      var valid = evaluator(copy, b + field.formatted(tuple));
      assertEquals(4, copy.allConstraints().size());
      for (var fact : copy.allConstraints()) check(valid, fact, TRUE);
      var invalid = evaluator(copy, b + field.formatted(""));
      assertEquals(2, copy.allConstraints().stream().filter(f -> f.accept(invalid) == FALSE).count());
      var expected = List.of(FALSE, FALSE, FALSE, TRUE);
      assertEquals(expected.size(), copy.getNumCmds());
      for (int i = 0; i < expected.size(); i++) check(valid, copy.getCmdFormula(i), expected.get(i));
      check(valid, retained, FALSE);
    }
  }
}
