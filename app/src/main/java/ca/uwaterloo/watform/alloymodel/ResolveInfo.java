package ca.uwaterloo.watform.alloymodel;

import static ca.uwaterloo.watform.utils.GeneralUtil.*;

import ca.uwaterloo.watform.alloyast.expr.AlloyExpr;
import ca.uwaterloo.watform.alloymodel.alloytype.AlloyUnionType;
import java.util.*;
import java.util.stream.Collectors;

class ResolveInfo {
  final AlloyUnionType type;
  final AlloyExpr exp;
  // these are the arities of expected arguments to a pred/fun
  final List<AlloyUnionType> argTypes;

  // KENG TODO: probably need returnType info here as well

  ResolveInfo(AlloyUnionType type, AlloyExpr exp) {
    this.type = type;
    this.exp = exp;
    this.argTypes = emptyList();
  }

  /*
  ResolveInfo(AlloyExpr exp) {
      this.arity = UNKNOWN_ARITY;
      this.exp = exp;
      this.argArities = emptyList();
  }
  */

  ResolveInfo(List<AlloyUnionType> argTypes, AlloyUnionType type, AlloyExpr exp) {
    this.argTypes = argTypes;
    this.type = type;
    this.exp = exp;
  }

  @Override
  public String toString() {
    return String.format(
        "(arity=%s, exp=%s, argArities=%s)",
        type.toString(),
        exp,
        argTypes.stream().map(a -> a.toString()).collect(Collectors.joining(", ", "[", "]")));
  }

  protected static final Optional<Integer> UNKNOWN_ARITY = Optional.empty();
  // private static final Optional<Integer> BOOLEAN_ARITY = Optional.of(1);
  protected static final Optional<Integer> ONE_ARITY = Optional.of(1);
  protected static final Optional<Integer> TWO_ARITY = Optional.of(2);
}
