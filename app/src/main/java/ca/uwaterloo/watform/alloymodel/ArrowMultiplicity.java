package ca.uwaterloo.watform.alloymodel;

import static ca.uwaterloo.watform.utils.GeneralUtil.*;

import ca.uwaterloo.watform.alloyast.AlloyQtEnum;
import ca.uwaterloo.watform.alloyast.expr.AlloyExpr;
import ca.uwaterloo.watform.alloyast.expr.binary.*;
import ca.uwaterloo.watform.alloyast.expr.misc.*;
import ca.uwaterloo.watform.alloyast.expr.unary.AlloyQtExpr;
import ca.uwaterloo.watform.alloyast.expr.var.*;
import ca.uwaterloo.watform.alloyexprvisitor.CollectExprVis;
import ca.uwaterloo.watform.utils.Pos;
import java.util.*;

/** Stateless lowering of resolved arrow bounds into ordinary formula trees. */
final class ArrowMultiplicity {
  private ArrowMultiplicity() {}

  static AlloyExpr unparenthesize(AlloyExpr expression) {
    while (expression instanceof AlloyParenExpr paren) expression = paren.sub;
    return expression;
  }

  /** Both operands are resolved. Apply whole-relation cardinality after subset and slice checks. */
  static AlloyExpr lowerSubset(
      AlloyCmpExpr membership, AlloyQtExpr multiplicity, Set<String> enclosingNames) {
    AlloyExpr result = lower(membership, enclosingNames);
    if (multiplicity == null || multiplicity.qt == AlloyQtEnum.SET) return result;
    return new AlloyAndExpr(membership.pos, result, multiplicity.rebuild(membership.left));
  }

  /** Lower an unnegated comparison; the caller handles whole-formula negation. */
  private static AlloyExpr lower(AlloyCmpExpr comparison, Set<String> enclosingNames) {
    var restriction = restriction(comparison.left, comparison.right, enclosingNames);
    if (restriction.isEmpty()) return comparison;
    AlloyExpr membership = comparison.rebuild(comparison.left, strip(comparison.right));
    return new AlloyAndExpr(comparison.pos, membership, restriction.get());
  }

  static Optional<AlloyExpr> restriction(
      AlloyExpr candidate, AlloyExpr bound, Set<String> enclosingNames) {
    if (!(unparenthesize(bound) instanceof AlloyArrowExpr)) return Optional.empty();
    Set<String> names = new HashSet<>(enclosingNames);
    var collector = new CollectExprVis<String>(ArrowMultiplicity::namesAt);
    names.addAll(collector.visit(bound));
    names.addAll(collector.visit(candidate));
    List<AlloyExpr> clauses = conditions(candidate, bound, List.of(), List.of(), names);
    return clauses.isEmpty() ? Optional.empty() : Optional.of(new AlloyBlock(clauses));
  }

  private static AlloyExpr strip(AlloyExpr bound) {
    bound = unparenthesize(bound);
    if (bound instanceof AlloyArrowExpr arrow)
      return product(arrow.pos, strip(arrow.left), strip(arrow.right));
    return bound;
  }

  private static AlloyArrowExpr product(Pos pos, AlloyExpr left, AlloyExpr right) {
    return new AlloyArrowExpr(pos, left, AlloyQtEnum.SET, AlloyQtEnum.SET, right);
  }

  private static AlloyExpr product(
      Pos pos, List<AlloyExpr> prefix, AlloyExpr middle, List<AlloyExpr> suffix) {
    List<AlloyExpr> factors = concat(newListWithOneMore(prefix, middle), suffix);
    return foldLeft(
        tail(factors), (result, factor) -> product(pos, result, factor), factors.getFirst());
  }

  /** Fixed prefix/suffix tuples select nested fibers without projecting away any columns. */
  private static List<AlloyExpr> conditions(
      AlloyExpr relation,
      AlloyExpr bound,
      List<AlloyExpr> prefix,
      List<AlloyExpr> suffix,
      Set<String> names) {
    bound = unparenthesize(bound);
    List<AlloyExpr> clauses = new ArrayList<>();
    if (bound instanceof AlloyArrowExpr arrow) {
      AlloyQtEnum images = arrow.mul2.orElse(AlloyQtEnum.SET);
      AlloyQtEnum preimages = arrow.mul1.orElse(AlloyQtEnum.SET);
      // For r in A -> one B, each a in A must give exactly one tuple in r & (a -> B).
      if (images != AlloyQtEnum.SET)
        clauses.addAll(
            allTuples(
                arrow.left,
                "<sm:image:",
                names,
                tuple ->
                    List.of(
                        new AlloyQtExpr(
                            arrow.pos,
                            images,
                            new AlloyIntersExpr(
                                arrow.pos,
                                relation,
                                product(
                                    arrow.pos,
                                    prefix,
                                    product(arrow.pos, tuple, strip(arrow.right)),
                                    suffix))))));
      if (preimages != AlloyQtEnum.SET)
        clauses.addAll(
            allTuples(
                arrow.right,
                "<sm:preimage:",
                names,
                tuple ->
                    List.of(
                        new AlloyQtExpr(
                            arrow.pos,
                            preimages,
                            new AlloyIntersExpr(
                                arrow.pos,
                                relation,
                                product(
                                    arrow.pos,
                                    prefix,
                                    product(arrow.pos, strip(arrow.left), tuple),
                                    suffix))))));
      clauses.addAll(
          allTuples(
              arrow.left,
              "<sm:image:",
              names,
              tuple ->
                  conditions(
                      relation, arrow.right, newListWithOneMore(prefix, tuple), suffix, names)));
      clauses.addAll(
          allTuples(
              arrow.right,
              "<sm:preimage:",
              names,
              tuple ->
                  conditions(relation, arrow.left, prefix, concat(List.of(tuple), suffix), names)));
    }
    return clauses;
  }

  private static List<AlloyExpr> allTuples(
      AlloyExpr domain,
      String purpose,
      Set<String> names,
      java.util.function.Function<AlloyExpr, List<AlloyExpr>> body) {
    AlloyQnameExpr tuple = fresh(domain.pos, purpose, names);
    List<AlloyExpr> clauses = body.apply(tuple);
    // Do not quantify an empty obligation: an unknown domain could make it UNKNOWN.
    if (clauses.isEmpty()) return List.of();
    // ONE binds one whole tuple even when the domain has several columns (SM-only syntax).
    AlloyDecl declaration =
        new AlloyDecl(
            domain.pos, false, false, false, List.of(tuple), false, AlloyQtEnum.ONE, strip(domain));
    AlloyExpr formula = clauses.size() == 1 ? clauses.getFirst() : new AlloyBlock(clauses);
    // Only singleton tuples satisfying the operand's own constraints impose an obligation.
    // This universal helper guard uses ordinary three-valued implication, not user eligibility.
    List<AlloyExpr> guards = conditions(tuple, domain, List.of(), List.of(), names);
    if (!guards.isEmpty())
      formula = new AlloyImpliesExpr(domain.pos, new AlloyBlock(guards), formula);
    return List.of(
        new AlloyQuantificationExpr(
            domain.pos, AlloyQuantificationExpr.Quant.ALL, List.of(declaration), formula));
  }

  private static AlloyQnameExpr fresh(Pos pos, String prefix, Set<String> names) {
    // These SM-only names cannot be source identifiers. Keep collision checks for AST inputs too.
    int suffix = 0;
    while (!names.add(prefix + suffix + ">")) suffix++;
    return new AlloyQnameExpr(pos, prefix + suffix + ">");
  }

  private static Set<String> namesAt(AlloyExpr expression) {
    Set<String> names = new HashSet<>();
    if (expression instanceof AlloyVarExpr variable) names.add(variable.getName());
    if (expression instanceof AlloyQnameExpr qname)
      qname.vars.forEach(part -> names.add(part.getName()));
    if (expression instanceof AlloyDecl declaration)
      declaration.qnames.forEach(qname -> names.add(qname.getName()));
    if (expression instanceof AlloyLetExpr let)
      let.asns.forEach(assignment -> names.add(assignment.qname.getName()));
    return names;
  }
}
