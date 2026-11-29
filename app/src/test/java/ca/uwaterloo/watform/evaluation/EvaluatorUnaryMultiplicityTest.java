package ca.uwaterloo.watform.evaluation;

import static ca.uwaterloo.watform.evaluation.ThreeVal.*;
import static ca.uwaterloo.watform.parser.AlloyParser.alloyParseFromCharStream;
import static ca.uwaterloo.watform.parser.AlloyParser.parseExpr;
import static ca.uwaterloo.watform.utils.GeneralUtil.*;
import static org.junit.jupiter.api.Assertions.*;

import ca.uwaterloo.watform.alloyast.AlloyQtEnum;
import ca.uwaterloo.watform.alloyast.expr.AlloyExpr;
import ca.uwaterloo.watform.alloyast.expr.binary.AlloyAndExpr;
import ca.uwaterloo.watform.alloyast.expr.binary.AlloyArrowExpr;
import ca.uwaterloo.watform.alloyast.expr.binary.AlloyCmpExpr;
import ca.uwaterloo.watform.alloyast.expr.misc.AlloyParenExpr;
import ca.uwaterloo.watform.alloyast.expr.unary.AlloyQtExpr;
import ca.uwaterloo.watform.alloyexprvisitor.CollectExprVis;
import ca.uwaterloo.watform.alloyexprvisitor.ReplaceExprVis;
import ca.uwaterloo.watform.alloyinterface.Instance;
import ca.uwaterloo.watform.alloymodel.AlloyModel;
import ca.uwaterloo.watform.alloymodel.AlloyModelError;
import ca.uwaterloo.watform.alloymodel.Qname;
import java.util.List;
import java.util.Set;
import org.antlr.v4.runtime.CharStreams;
import org.junit.jupiter.api.Test;

class EvaluatorUnaryMultiplicityTest {
  private static AlloyModel model(String source) {
    return new AlloyModel(
        alloyParseFromCharStream(CharStreams.fromString(source), "unary-multiplicity.als"));
  }

  private static FormulaEvaluator evaluator(AlloyModel model) {
    String xml =
        "<alloy><instance bitwidth=\"4\" maxseq=\"4\"><sig label=\"univ\" ID=\"0\""
            + " builtin=\"yes\"/></instance></alloy>";
    return new FormulaEvaluator(new EvaluationTable(new Instance(xml), model), false);
  }

  private static void assertFormula(ThreeVal expected, String source) {
    // Parse a complete file: parseExpr alone can accept a prefix of malformed input.
    AlloyModel model = model("fact { " + source + " }");
    model.resolve();
    assertEquals(expected, model.allConstraints().getFirst().accept(evaluator(model)), source);
  }

  private static void assertFormula(ThreeVal expected, AlloyExpr expression) {
    AlloyModel model = model("");
    model.createConstraint("this", expression);
    model.resolve();
    assertEquals(
        expected,
        model.allConstraints().getFirst().accept(evaluator(model)),
        expression.toString());
  }

  private static AlloyExpr setMembership(
      String relation, boolean negated, String bound, int parentheses) {
    // SET is supported by the AST, but the grammar has no standalone 'set E' expression.
    AlloyExpr annotated = new AlloyQtExpr(AlloyQtEnum.SET, parseExpr(bound));
    for (int i = 0; i < parentheses; i++) annotated = new AlloyParenExpr(annotated);
    return new AlloyCmpExpr(parseExpr(relation), negated, AlloyCmpExpr.Comp.IN, annotated);
  }

  @Test
  void membershipCombinesSubsetAndEveryUnaryMultiplicity() {
    String[] relations = {"none", "0", "(0 + 1)", "2", "(0 + 2)"};
    int[] sizes = {0, 1, 2, 1, 2};
    for (String multiplicity : List.of("one", "lone", "some", "set")) {
      for (int i = 0; i < relations.length; i++) {
        boolean cardinality =
            switch (multiplicity) {
              case "one" -> sizes[i] == 1;
              case "lone" -> sizes[i] <= 1;
              case "some" -> sizes[i] > 0;
              default -> true;
            };
        ThreeVal expected = i < 3 && cardinality ? TRUE : FALSE;
        if (multiplicity.equals("set")) {
          for (int parentheses = 0; parentheses < 3; parentheses++) {
            assertFormula(expected, setMembership(relations[i], false, "(0 + 1)", parentheses));
            assertFormula(
                expected.not(), setMembership(relations[i], true, "(0 + 1)", parentheses));
          }
          continue;
        }
        for (String bound :
            List.of(
                multiplicity + " (0 + 1)",
                "(" + multiplicity + " (0 + 1))",
                "((" + multiplicity + " ((0 + 1))))")) {
          assertFormula(expected, relations[i] + " in " + bound);
          assertFormula(expected.not(), relations[i] + " not in " + bound);
        }
      }
    }
  }

  @Test
  void negatedMembershipNegatesTheWholeCondition() {
    assertFormula(TRUE, "none not in one (0 + 1)");
    assertFormula(TRUE, "(0 + 1) not in lone (0 + 1)");
    assertFormula(FALSE, "0 not in one (0 + 1)");
    assertFormula(TRUE, "2 not in some (0 + 1)");
  }

  @Test
  void unknownMembershipAndCardinalityUseExistingThreeValuedConjunction() {
    String unspecified = "((0 + 8) & (0 + 8))";
    assertFormula(UNKNOWN, "8 in one 8");
    assertFormula(UNKNOWN, "8 not in one 8");
    assertFormula(UNKNOWN, "8 in some 8");
    assertFormula(UNKNOWN, "0 in one " + unspecified);
    assertFormula(FALSE, "none in one " + unspecified);
    assertFormula(TRUE, "none not in one " + unspecified);
    assertFormula(TRUE, "none in lone " + unspecified);
    assertFormula(TRUE, setMembership("none", false, unspecified, 0));
    assertFormula(FALSE, "none in some " + unspecified);
    assertFormula(FALSE, "8 in one (0 + 1)");
    assertFormula(TRUE, "8 not in lone (0 + 1)");
    assertFormula(FALSE, "(0 + 8) in one " + unspecified);
    assertFormula(FALSE, "(0 + 8) in lone " + unspecified);
  }

  @Test
  void subsetMembershipIsEvaluatedBeforeTheCardinalityCondition() {
    // Even though 'one none' is false, evaluating the subset bound is still required first.
    for (String operator : List.of("in", "not in")) {
      var error =
          assertThrows(
              AlloyEvaluatorError.class,
              () -> assertFormula(FALSE, "none " + operator + " one (1 fun/div 0)"));
      assertTrue(error.getMessage().contains("zero divisor"));
    }
  }

  @Test
  void multiplicityWrappersPreserveTheUnderlyingRelationArity() {
    assertFormula(TRUE, "(0 -> 1) in one (0 -> 1)");
    assertFormula(FALSE, "(none -> none) in one (0 -> 1)");
    assertFormula(TRUE, "(none -> none) in lone (0 -> 1)");
    assertFormula(FALSE, "((0 -> 1) + (1 -> 0)) in one ((0 -> 1) + (1 -> 0))");
    assertFormula(TRUE, "((0 -> 1) + (1 -> 0)) in some ((0 -> 1) + (1 -> 0))");
    assertFormula(TRUE, setMembership("(0 -> 1)", false, "(0 -> 1)", 0));
  }

  @Test
  void subsetArityCheckingUsesTheBoundInsideItsMultiplicityWrapper() {
    AlloyModel model = model("");
    model.createConstraint("this", parseExpr("0 in one (0 -> 1)"));
    assertThrows(AlloyModelError.class, model::resolve);
  }

  @Test
  void stackedLeadingMultiplicitiesAreRejectedThroughParentheses() {
    for (String outer : List.of("one", "lone", "some")) {
      for (String inner : List.of("one", "lone", "some")) {
        for (String operator : List.of("in", "not in")) {
          AlloyModel model =
              model("fact { none " + operator + " ((" + outer + " (((" + inner + " (0 + 1)))))) }");
          var error = assertThrows(AlloyModelError.class, model::resolve);
          assertTrue(error.getMessage().contains("only one leading multiplicity"));
        }
      }
    }
  }

  @Test
  void stackedAstMultiplicitiesIncludingSetAreRejected() {
    for (AlloyQtEnum outer : AlloyQtEnum.MUL) {
      for (AlloyQtEnum inner : AlloyQtEnum.MUL) {
        for (boolean negated : List.of(false, true)) {
          AlloyModel model = model("");
          AlloyExpr bound =
              new AlloyQtExpr(
                  outer, new AlloyParenExpr(new AlloyQtExpr(inner, parseExpr("0 + 1"))));
          model.createConstraint(
              "this", new AlloyCmpExpr(parseExpr("none"), negated, AlloyCmpExpr.Comp.IN, bound));
          var error = assertThrows(AlloyModelError.class, model::resolve);
          assertTrue(error.getMessage().contains("only one leading multiplicity"));
        }
      }
    }
  }

  @Test
  void singleWrappersKeepDeepParenthesesAndDistinctArrowMultiplicities() {
    String bound = "one (0 + 1)";
    for (int i = 0; i < 12; i++) bound = "(" + bound + ")";
    assertFormula(TRUE, "0 in " + bound);
    assertFormula(FALSE, "none in " + bound);

    // An endpoint annotation is not a second leading wrapper.
    AlloyModel model = model("fact { (0 -> 1) in (one ((0 -> one 1))) }");
    assertDoesNotThrow(model::resolve);
    assertEquals(TRUE, model.allConstraints().getFirst().accept(evaluator(model)));
    var arrows =
        new CollectExprVis<AlloyExpr>(
            e ->
                e instanceof AlloyArrowExpr arrow && arrow.mul2.orElse(null) != AlloyQtEnum.SET
                    ? Set.of(e)
                    : Set.of());
    assertEquals(0, arrows.visit(model.allConstraints().getFirst()).size());
  }

  private static List<AlloyExpr> expressions(AlloyModel model) {
    List<AlloyExpr> expressions =
        newListWithOneMore(model.allConstraints(), model.predFunBody(Qname.thisQname("p")));
    for (int i = 0; i < model.getNumCmds(); i++) expressions.add(model.getCmdFormula(i));
    return expressions;
  }

  @Test
  void loweringSurvivesRepeatedResolutionAcrossFactsCallablesAssertionsAndCommands() {
    AlloyModel model =
        model(
            """
            pred p { none not in one (0 + 1) }
            fact { none not in one (0 + 1) }
            assert a { none not in one (0 + 1) }
            run { none not in one (0 + 1) }
            run p
            check a
            """);
    String source = model.toString();
    model.resolve();
    List<String> resolved = expressions(model).stream().map(Object::toString).toList();
    for (int pass = 0; pass < 3; pass++) {
      model.resolve();
      assertEquals(source, model.toString());
      assertEquals(resolved, expressions(model).stream().map(Object::toString).toList());
      for (AlloyExpr expression : expressions(model))
        assertEquals(TRUE, expression.accept(evaluator(model)));
      // This predicate is revisited every pass; its lowering must contain exactly one conjunction.
      var conjunctions =
          new CollectExprVis<AlloyExpr>(e -> e instanceof AlloyAndExpr ? Set.of(e) : Set.of());
      assertEquals(1, conjunctions.visit(model.predFunBody(Qname.thisQname("p"))).size());
    }
  }

  @Test
  void loweredMeaningIsContainedInTheExpressionTree() {
    AlloyModel model = model("");
    model.createConstraint("this", parseExpr("none in one (0 + 1)"));
    model.resolve();
    AlloyExpr expression = model.allConstraints().getFirst();
    AlloyExpr rebuilt = new ReplaceExprVis(e -> false, e -> e, true).visit(expression);
    AlloyModel other = model("");
    other.resolve();
    assertEquals(FALSE, expression.accept(evaluator(other)));
    assertEquals(FALSE, rebuilt.accept(evaluator(other)));
  }
}
