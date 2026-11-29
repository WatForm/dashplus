package ca.uwaterloo.watform.evaluation;

import static ca.uwaterloo.watform.evaluation.EvaluatorBinaryArrowMultiplicityTest.*;
import static ca.uwaterloo.watform.evaluation.ThreeVal.*;
import static ca.uwaterloo.watform.parser.AlloyParser.parseExpr;
import static org.junit.jupiter.api.Assertions.*;

import ca.uwaterloo.watform.alloyast.AlloyQtEnum;
import ca.uwaterloo.watform.alloyast.expr.misc.*;
import ca.uwaterloo.watform.alloyast.expr.var.AlloyQnameExpr;
import ca.uwaterloo.watform.alloyexprvisitor.ReplaceExprVis;
import ca.uwaterloo.watform.alloymodel.AlloyModel;
import java.util.List;
import org.junit.jupiter.api.Test;

class EvaluatorDeclarationRestrictionTest {
  private static void check(AlloyModel model, AlloyDecl decl, String candidate, ThreeVal expected) {
    var restriction = model.candidateRestriction(decl, parseExpr(candidate)).orElseThrow();
    assertEquals(expected, restriction.accept(evaluator(model)));
  }

  @Test
  void emptyCandidateStaysIneligibleAcrossRebuildResolveAndCopy() {
    var original = resolved("some r: 0 -> one 1 | no r");
    var copy = original.copy();
    for (var model : List.of(original, copy)) {
      for (int pass = 0; pass < 2; pass++) {
        model.resolve();
        var formula = (AlloyQuantificationExpr) model.allConstraints().getFirst();
        var rebuilt = (AlloyQuantificationExpr) new ReplaceExprVis(e -> false, e -> e).visit(formula);
        assertNotSame(formula.decls.getFirst(), rebuilt.decls.getFirst());
        for (var quantifier : List.of(formula, rebuilt)) {
          assertEquals(FALSE, quantifier.accept(evaluator(model)));
          var decl = quantifier.decls.getFirst();
          assertEquals(AlloyQtEnum.SET, decl.mul.orElseThrow());
          check(model, decl, "none -> none", FALSE);
          check(model, decl, "0 -> 1", TRUE);
        }
      }
    }
  }

  @Test
  void substitutionChangesTheDerivedCheckAndPreservesTheOriginal() {
    var model = model("fun target: Int { 1 } fact { some r: 0 -> one target | no r }");
    model.resolve();
    var formula = (AlloyQuantificationExpr) model.allConstraints().getFirst();
    var substituted = (AlloyQuantificationExpr) new ReplaceExprVis(
        e -> e instanceof AlloyQnameExpr name && name.label.equals("this/target"),
        e -> parseExpr("2"), true).visit(formula);
    check(model, substituted.decls.getFirst(), "0 -> 2", TRUE);
    check(model, substituted.decls.getFirst(), "0 -> 1", FALSE);
    check(model, formula.decls.getFirst(), "0 -> 1", TRUE);

    var other = model("fun target: Int { 2 }");
    other.resolve();
    check(other, formula.decls.getFirst(), "0 -> 2", TRUE);
    check(other, formula.decls.getFirst(), "0 -> 1", FALSE);
  }

  @Test
  void ordinaryDomainsAndPlainProductsNeedNoExtraCheck() {
    for (String bound : List.of("lone 0", "set (0 -> 1)")) {
      var model = resolved("some r: " + bound + " | no r");
      var formula = (AlloyQuantificationExpr) model.allConstraints().getFirst();
      assertTrue(model.candidateRestriction(formula.decls.getFirst(), parseExpr("r")).isEmpty());
    }
  }
}
