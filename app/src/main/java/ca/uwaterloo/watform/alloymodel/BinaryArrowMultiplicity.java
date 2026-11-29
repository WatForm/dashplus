package ca.uwaterloo.watform.alloymodel;

import ca.uwaterloo.watform.alloyast.AlloyQtEnum;
import ca.uwaterloo.watform.alloyast.expr.AlloyExpr;
import ca.uwaterloo.watform.alloyast.expr.binary.*;
import ca.uwaterloo.watform.alloyast.expr.misc.*;
import ca.uwaterloo.watform.alloyast.expr.unary.AlloyQtExpr;
import ca.uwaterloo.watform.alloyast.expr.var.*;
import ca.uwaterloo.watform.alloyexprvisitor.CollectExprVis;
import ca.uwaterloo.watform.utils.Pos;
import java.util.*;

/** Stateless lowering of resolved binary arrow bounds into ordinary formula trees. */
final class BinaryArrowMultiplicity {
  private BinaryArrowMultiplicity() {}

  static AlloyExpr unparenthesize(AlloyExpr expression) {
    while (expression instanceof AlloyParenExpr paren) expression = paren.sub;
    return expression;
  }

  static boolean constrained(AlloyExpr expression) {
    expression = unparenthesize(expression);
    if (!(expression instanceof AlloyArrowExpr arrow)) return false;
    return arrow.mul1.orElse(AlloyQtEnum.SET) != AlloyQtEnum.SET
        || arrow.mul2.orElse(AlloyQtEnum.SET) != AlloyQtEnum.SET
        || constrained(arrow.left)
        || constrained(arrow.right);
  }

  static AlloyExpr lower(
      AlloyCmpExpr comparison, AlloyArrowExpr bound, Set<String> enclosingNames) {
    Set<String> names = new HashSet<>(enclosingNames);
    names.addAll(new CollectExprVis<String>(BinaryArrowMultiplicity::namesAt).visit(comparison));
    AlloyExpr relation = comparison.left;
    AlloyExpr result =
        new AlloyCmpExpr(
            comparison.pos,
            relation,
            false,
            AlloyCmpExpr.Comp.IN,
            product(bound.pos, bound.left, bound.right));

    // Every left-domain atom must have the required number of images, including zero images.
    AlloyQtEnum images = bound.mul2.orElse(AlloyQtEnum.SET);
    if (images != AlloyQtEnum.SET) {
      AlloyQnameExpr atom = fresh(bound.pos, "<sm:image:", names);
      AlloyExpr slice =
          new AlloyIntersExpr(bound.pos, relation, product(bound.pos, atom, bound.right));
      result =
          new AlloyAndExpr(comparison.pos, result, all(bound.pos, atom, bound.left, images, slice));
    }

    // Independently, every right-domain atom must have the required number of preimages.
    AlloyQtEnum preimages = bound.mul1.orElse(AlloyQtEnum.SET);
    if (preimages != AlloyQtEnum.SET) {
      AlloyQnameExpr atom = fresh(bound.pos, "<sm:preimage:", names);
      AlloyExpr slice =
          new AlloyIntersExpr(bound.pos, relation, product(bound.pos, bound.left, atom));
      result =
          new AlloyAndExpr(
              comparison.pos, result, all(bound.pos, atom, bound.right, preimages, slice));
    }
    return result;
  }

  private static AlloyArrowExpr product(Pos pos, AlloyExpr left, AlloyExpr right) {
    return new AlloyArrowExpr(pos, left, AlloyQtEnum.SET, AlloyQtEnum.SET, right);
  }

  private static AlloyExpr all(
      Pos pos, AlloyQnameExpr atom, AlloyExpr domain, AlloyQtEnum multiplicity, AlloyExpr slice) {
    AlloyDecl declaration =
        new AlloyDecl(pos, false, false, false, List.of(atom), false, AlloyQtEnum.ONE, domain);
    return new AlloyQuantificationExpr(
        pos,
        AlloyQuantificationExpr.Quant.ALL,
        List.of(declaration),
        new AlloyQtExpr(pos, multiplicity, slice));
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
