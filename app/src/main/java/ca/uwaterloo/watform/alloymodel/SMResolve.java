/*
    This is the class where the resolve functions are defined.
    These functions are passed to parent class through super().

    There are four parts to this file:
    1) init
    2) resolve used by all SM classes (this is top-level call)
    3) definitions of resolve1 and resolve2 (which are passed as args in super() of resolve)
    4) visitor over expressions to calculate and set multiplicities

*/

package ca.uwaterloo.watform.alloymodel;

import static ca.uwaterloo.watform.alloyast.AlloyStrings.*;
import static ca.uwaterloo.watform.alloyast.expr.AlloyExprFactory.*;
import static ca.uwaterloo.watform.alloymodel.Qname.*;
import static ca.uwaterloo.watform.alloymodel.ResolveInfo.*;
import static ca.uwaterloo.watform.utils.GeneralUtil.*;
import static ca.uwaterloo.watform.utils.Reporter.*;

import ca.uwaterloo.watform.alloyast.AlloyQtEnum;
import ca.uwaterloo.watform.alloyast.AssumptionError;
import ca.uwaterloo.watform.alloyast.expr.AlloyExpr;
import ca.uwaterloo.watform.alloyast.expr.binary.*;
import ca.uwaterloo.watform.alloyast.expr.misc.*;
import ca.uwaterloo.watform.alloyast.expr.misc.AlloyDecl;
import ca.uwaterloo.watform.alloyast.expr.unary.*;
import ca.uwaterloo.watform.alloyast.expr.var.*;
import ca.uwaterloo.watform.alloyexprvisitor.AlloyExprVis;
import ca.uwaterloo.watform.alloymodel.alloytype.AlloyRelationType;
import ca.uwaterloo.watform.alloymodel.alloytype.AlloyUnionType;
// import ca.uwaterloo.watform.dashast.dashref.DashRef;
import ca.uwaterloo.watform.utils.ImplementationError;
import ca.uwaterloo.watform.utils.Reporter;
import java.util.*;

public class SMResolve extends SMCmds {

  // 1) init

  protected SMResolve() {}

  protected SMResolve(SMResolve other) {
    super(other);
    // no state to copy here
  }

  public void debug() {
    // System.out.println(this.toString());
    debugSMSigs();
    debugSMImports();
    debugSMFields();
    debugSMPredFuns();
    debugSMConstraints();
    debugSMCmds();
  }

  // 2) resolve -- this is top-level resolve in all classes

  public void resolve() {
    if (this.createSM) {
      // order here matters
      System.out.println("Resolving Alloy Model");
      this.resolveSMSigs(); // includes resolving sigs passed to imports
      System.out.println("")
      this.resolveSMImports(); // check sig names substituted for parameters
      // will be used in expressions
      this.resolveSMFields(this::resolve1);
      this.resolveSMPredFuns(this::resolve1, this::resolve2);
      this.resolveSMConstraints(this::resolve2);
      this.resolveSMCmds(this::resolve2);
    }
  }

  // 3) definitions of resolve1 and resolve2 -----------------------------------

  // this state is only used for calculation of resolve1 and resolve2

  // parent signature for resolving field bounding expressions
  // only has a value when checking a bounding expression
  private Optional<Qname> sigParentOfField = Optional.empty();

  // private String nameSpace = AlloyStrings.THIS;

  private Boolean usePredFun = false;
  private String nameSpace;

  // depends only on sigs/fields (not pred/funs)
  // returns both an expr and an arity
  // used for bounding expressions and args and return types

  public ResolveInfo resolve1(
      AlloyExpr e, String nameSpace, Optional<String> sigParentOfField, List<AlloyDecl> args) {
    if (sigParentOfField.isPresent())
      this.sigParentOfField = Optional.of(nameSpaceQname(nameSpace, sigParentOfField.get()));
    else this.sigParentOfField = Optional.empty();
    this.nameSpace = nameSpace;
    this.usePredFun = false;
    ResolveVis resolveVis = new ResolveVis(this.nameSpace);
    for (AlloyDecl arg : args) {
      for (AlloyDecl d : arg.expand()) {
        ResolveInfo dResult = resolveVis.visit(d.expr);
        resolveVis.localPush(nameSpaceQname(nameSpace, d.getName()), dResult.type);
      }
    }
    return resolveVis.visit(e);
  }

  // depends on sigs/fields/pred/fun
  // most places this only needs to return an expression, but in resolving predfun body
  // it also needs to check the arity of the body against the arity of the return type
  // so it needs the arity returned
  public ResolveInfo resolve2(AlloyExpr e, String nameSpace, List<AlloyDecl> args) {
    this.sigParentOfField = Optional.empty();
    this.nameSpace = nameSpace;
    this.usePredFun = true;

    ResolveVis resolveVis = new ResolveVis(this.nameSpace);
    for (AlloyDecl arg : args) {
      for (AlloyDecl d : arg.expand()) {
        ResolveInfo dResult = resolveVis.visit(d.expr);
        resolveVis.localPush(nameSpaceQname(nameSpace, d.getName()), dResult.type);
      }
    }
    return resolveVis.visit(e);
    // don't need to take local vars off the stack b/c visitor ends here
  }

  class ResolveVis implements AlloyExprVis<ResolveInfo> {
    /*

    4) Expression visitor -------------------------------------------

    Calculate arities and
    set default multiplicities in any expr
    * every visit function returns a Result that contains both an arity and an expr with mul defaults set within it; it may include a list of arities for arguments to a pred/fun
    * if there are arities errors or we can't calc arity enough to figure out mul defaults, an AlloyModelError exception is thrown

    a) Calculate arities
    * a certain about of UNKNOWN is tolerated, but in the future we may want to remove this
    so errors are only thrown if we NEED to know that arity to set mul defaults.
    * Booleans are treated as arity 1 (no typechecking is done) so that predicates can be processed as both p[a,b,c] and c.b.a.p

    b) Mul Defaults:
    * if an arrow doesn't have a mul at an end, it becomes SET
    * in a decl, if expr is unary and no mul, mul becomes ONE
    * in a decl, if expr is not unary and no mul, mul becomes SET and issues a Warning


    */

    String nameSpaceWithin;

    ResolveVis(String nameSpaceWithin) {
      this.localTypes = new ArrayDeque<>();
      this.nameSpaceWithin = nameSpaceWithin;
    }

    // need a context of arities for let expressions, quantified variables, etc.
    // needs to be a stack to pop vars on and off
    private Deque<Map.Entry<Qname, AlloyUnionType>> localTypes;

    // namespace for these is THIS_NAMESPACE
    private void localPush(Qname qname, AlloyUnionType type) {
      localTypes.push(new AbstractMap.SimpleEntry<>(qname, type));
      // System.out.println("local push of: " + qname.toString());
      // System.out.println(localTypes);
    }

    private void localPop() {
      localTypes.pop();
    }

    private AlloyUnionType localLookup(Qname qname) {
      for (Map.Entry<Qname, AlloyUnionType> entry : localTypes) {
        Qname q = entry.getKey();
        if (q.name.equals(qname.name)
            & (qname.nameSpace.equals(UNKNOWN_NAMESPACE) || q.nameSpace.equals(qname.nameSpace))) {
          return entry.getValue(); // first match = most recent
        }
      }
      return new AlloyUnionType();
    }

    // the following are used outside this arity checker for fun/pred paragraphs
    // for use by a predicate or function paragraphs in Alloy
    // it has local decls
    public void localEnvPush(List<AlloyDecl> decls) {
      for (AlloyDecl d : decls) {
        for (AlloyDecl dd : d.expand()) {
          ResolveInfo dResult = this.visit(dd.expr);
          localPush(nameSpaceQname(LOCAL_NAMESPACE, dd.getName()), dResult.type);
        }
      }
    }

    public void localEnvPop(List<AlloyDecl> decls) {
      for (AlloyDecl d : decls) {
        for (AlloyDecl dd : d.expand()) localPop();
      }
    }

    // --------------

    /*
    // helper functions for conditions that should throw errors in arity checking
    private void notUnknown(ResolveInfo r) {
        if (r.arity.equals(UNKNOWN_ARITY)) {
            throw AlloyModelError.unknownArity(r.exp.pos, r.exp.toString());
        }
    }
    */

    private void applyArity(ResolveInfo res, int arity) {
      res.type.applyArity(arity);
      if (res.type.isEmpty())
        throw AlloyModelError.boundingTypeIsEmpty(res.exp.pos, res.exp.toString());
    }

    private void noArgTypes(ResolveInfo leftResult, ResolveInfo rightResult) {
      if (!leftResult.argTypes.isEmpty() || (!rightResult.argTypes.isEmpty()))
        throw AlloyModelError.mustBeDotOrBoxJoin(leftResult.exp.pos, leftResult.exp.toString());
    }

    private void noArgTypes(ResolveInfo result) {
      if (!result.argTypes.isEmpty())
        throw AlloyModelError.mustBeDotOrBoxJoin(result.exp.pos, result.exp.toString());
    }

    private void equalTypeArities(ResolveInfo leftResult, ResolveInfo rightResult) {
      leftResult.type.applyEqualArity(rightResult.type);
      if (leftResult.type.isEmpty())
        throw AlloyModelError.boundingTypeIsEmpty(leftResult.exp.pos, leftResult.exp.toString());
      if (rightResult.type.isEmpty())
        throw AlloyModelError.boundingTypeIsEmpty(rightResult.exp.pos, rightResult.exp.toString());
    }

    // --------------------------------------------------------
    // an instance of AlloyExprVis follows

    // expr.binary ----------------------------------------

    // helper functions for binary expressions
    ResolveInfo binaryBooleanInOut(AlloyBinaryExpr binExpr) {
      // KENG TODO: if this is a x <: f, we have to look to see if x resolves f
      // look for x is an AlloyQnameExpr and fieldQnameMatches(Qname[namespace x, name x, name
      // f])
      // to see if there is a possible match
      ResolveInfo leftResult = this.visit(binExpr.left);
      ResolveInfo rightResult = this.visit(binExpr.right);

      // throws an error
      noArgTypes(leftResult, rightResult);
      // must have Boolean type args
      if (!leftResult.type.equals(AlloyUnionType.FORMULA_TYPE)) {
        throw AlloyModelError.mustBeFormula(binExpr.left.pos, binExpr.left.toString());
      } else if (!rightResult.type.equals(AlloyUnionType.FORMULA_TYPE)) {
        throw AlloyModelError.mustBeFormula(binExpr.right.pos, binExpr.right.toString());
      }

      // can see if qname namespace + sig parent is the same as x
      // for x <: f, see if x resolves f by ensuring:
      //  - x is an AlloyQnameExpr
      //  - fieldQnameMatches(Qname[namespace x, name x, name f]) is true
      /**
       * List<Qname> matches = fieldQnameMatches(new Qname(leftResult.namespace, leftResult.name,
       * rightResult.name)); if (matches.isEmpty()) { // KSE todo: should be more descriptive than
       * should not reach throw AlloyModelError.shouldNotReach(binExpr.left.pos,
       * binExpr.left.toString()); }*
       */

      AlloyExpr resultExpr = binExpr.rebuild(leftResult.exp, rightResult.exp);
      return new ResolveInfo(AlloyUnionType.FORMULA_TYPE, resultExpr);
    }

    ResolveInfo binaryEqualArityArgsBooleanOut(AlloyBinaryExpr binExpr) {
      ResolveInfo leftResult = this.visit(binExpr.left);
      ResolveInfo rightResult = this.visit(binExpr.right);

      // throws an error
      noArgTypes(leftResult, rightResult);
      equalTypeArities(leftResult, rightResult);
      AlloyExpr resultExpr = binExpr.rebuild(leftResult.exp, rightResult.exp);
      return new ResolveInfo(AlloyUnionType.FORMULA_TYPE, resultExpr);
    }

    ResolveInfo binaryNumOp(AlloyBinaryExpr binExpr) {
      ResolveInfo leftResult = this.visit(binExpr.left);
      ResolveInfo rightResult = this.visit(binExpr.right);
      AlloyExpr resultExpr = binExpr.rebuild(leftResult.exp, rightResult.exp);

      // must have Integer type args
      if (!leftResult.type.equals(AlloyUnionType.INTEGER_TYPE))
        throw AlloyModelError.mustBeUnary(binExpr.left.pos, binExpr.left.toString());
      else if (!rightResult.type.equals(AlloyUnionType.INTEGER_TYPE))
        throw AlloyModelError.mustBeUnary(binExpr.right.pos, binExpr.right.toString());
      else return new ResolveInfo(AlloyUnionType.INTEGER_TYPE, resultExpr);
    }

    // binary expression visitors

    @Override
    public ResolveInfo visit(AlloyBinaryExpr binExpr) {
      // System.out.println(binExpr.getClass().toString());
      throw AlloyModelImplError.shouldNotReach();
    }

    @Override
    public ResolveInfo visit(AlloyAndExpr binExpr) {
      System.out.println("[AlloyType] AlloyAndExpr: " + binExpr.toString());
      return binaryBooleanInOut(binExpr);
    }

    @Override
    public ResolveInfo visit(AlloyArrowExpr binExpr) {
      // this is the only binExpr that needs default multiplicities added
      // if there is no mul provided, default is SET regardless of arity of args

      System.out.println("[AlloyType] AlloyArrowExpr: " + binExpr.toString());
      ResolveInfo leftResult = this.visit(binExpr.left);
      ResolveInfo rightResult = this.visit(binExpr.right);

      // throws an error
      noArgTypes(leftResult, rightResult);

      Optional<AlloyQtEnum> mul1 = ((AlloyArrowExpr) binExpr).mul1;
      if (mul1.isEmpty()) {
        mul1 = Optional.of(AlloyQtEnum.SET);
      }
      Optional<AlloyQtEnum> mul2 = ((AlloyArrowExpr) binExpr).mul2;
      if (mul2.isEmpty()) {
        mul2 = Optional.of(AlloyQtEnum.SET);
      }
      AlloyExpr resultExp =
          new AlloyArrowExpr(
              binExpr.pos, leftResult.exp, mul1.orElse(null), mul2.orElse(null), rightResult.exp);

      /*
      if (leftResult.arity.equals(UNKNOWN_ARITY)) {
          return new ResolveInfo(resultExp);
      } else if (rightResult.arity.equals(UNKNOWN_ARITY)) {
          return new ResolveInfo(resultExp);
      } else {
      */
      return new ResolveInfo(leftResult.type.extend(rightResult.type), resultExp);
      // }
    }

    @Override
    public ResolveInfo visit(AlloyCmpExpr binExpr) {
      System.out.println("[AlloyType] AlloyCmpExpr: " + binExpr.toString());
      ResolveInfo leftResult = this.visit(binExpr.left);
      ResolveInfo rightResult = this.visit(binExpr.right);

      // throws an error
      noArgTypes(leftResult, rightResult);
      AlloyExpr resultExpr = binExpr.rebuild(leftResult.exp, rightResult.exp);
      if (binExpr.comp.equals(AlloyCmpExpr.Comp.IN)) {
        // subset
        equalTypeArities(leftResult, rightResult);
        return new ResolveInfo(AlloyUnionType.FORMULA_TYPE, resultExpr); // Formula
      } else {
        // must be numbers
        if (!leftResult.type.equals(AlloyUnionType.INTEGER_TYPE)) {
          System.out.println("resolving in: " + binExpr.toString());
          System.out.println("arity of left is: " + Integer.toString(leftResult.type.getArity()));
          throw AlloyModelError.mustBeUnary(binExpr.left.pos, binExpr.left.toString());
        } else if (!rightResult.type.equals(AlloyUnionType.INTEGER_TYPE))
          throw AlloyModelError.mustBeUnary(binExpr.right.pos, binExpr.right.toString());
        else return new ResolveInfo(AlloyUnionType.FORMULA_TYPE, resultExpr); // Formula
      }
    }

    @Override
    public ResolveInfo visit(AlloyDiffExpr binExpr) {
      // R - S
      System.out.println("[AlloyType] AlloyDiffExpr: " + binExpr.toString());
      ResolveInfo leftResult = this.visit(binExpr.left);
      ResolveInfo rightResult = this.visit(binExpr.right);

      // throws an error
      noArgTypes(leftResult, rightResult);
      equalTypeArities(leftResult, rightResult);
      AlloyExpr resultExpr = binExpr.rebuild(leftResult.exp, rightResult.exp);
      return new ResolveInfo(leftResult.type.intersect(rightResult.type), resultExpr);
    }

    @Override
    public ResolveInfo visit(AlloyDomRestrExpr binExpr) {
      // s <: r
      System.out.println("[AlloyType] AlloyDomRestrExpr: " + binExpr.toString());
      ResolveInfo leftResult = this.visit(binExpr.left);
      ResolveInfo rightResult = this.visit(binExpr.right);
      // throws an error
      noArgTypes(leftResult, rightResult);
      applyArity(leftResult, 1);
      AlloyExpr resultExpr = binExpr.rebuild(leftResult.exp, rightResult.exp);
      return new ResolveInfo(rightResult.type.domainRestrict(leftResult.type), resultExpr);
    }

    @Override
    public ResolveInfo visit(AlloyDotExpr binExpr) {
      // a.b
      // b could be a pred/fun call means b[a]
      System.out.println("[AlloyType] AlloyDotExpr: " + binExpr.toString());
      ResolveInfo leftResult = this.visit(binExpr.left);
      ResolveInfo rightResult = this.visit(binExpr.right);
      AlloyExpr resultExpr = binExpr.rebuild(leftResult.exp, rightResult.exp);
      if (!leftResult.argTypes.isEmpty())
        throw AlloyModelError.missingArgsToPredFunCall(binExpr.left.pos, binExpr.left.toString());
      // KENG TODO: somewhere in here perhaps to check against return type of pred/fun if
      // it is a pred/fun call
      if (rightResult.argTypes.isEmpty()) {
        // b is not a pred/fun call
        // notUnknown(leftResult);
        // notUnknown(rightResult);
        // Optional<Integer> returnArity =
        //     Optional.of(leftResult.arity.get() + rightResult.arity.get() - 2);
        return new ResolveInfo(leftResult.type.compose(rightResult.type), resultExpr);
      } else {
        // a.b where b is a fun or pred so "a" is the arg to the fun/pred
        if (leftResult.type.equals(rightResult.argTypes.get(0))) {
          // go up to look for another argument if needed
          return new ResolveInfo(
              rightResult.type.satisfyParam(leftResult.type.toBasicType()), resultExpr);
        } else {
          throw AlloyModelError.typeMismatchPredFunCall(
              binExpr.left.pos,
              binExpr.right.toString(),
              binExpr.left.toString(),
              rightResult.argTypes.get(0),
              leftResult.type);
        }
      }
    }

    @Override
    public ResolveInfo visit(AlloyEqualsExpr binExpr) {
      System.out.println("[AlloyType] AlloyEqualsExpr: " + binExpr.toString());
      return binaryEqualArityArgsBooleanOut(binExpr);
    }

    @Override
    public ResolveInfo visit(AlloyFunAddExpr binExpr) {
      // I think this is a + b
      System.out.println("[AlloyType] AlloyFunAddExpr: " + binExpr.toString());
      return binaryNumOp(binExpr);
    }

    @Override
    public ResolveInfo visit(AlloyFunDivExpr binExpr) {
      // I think this is a / b
      System.out.println("[AlloyType] AlloyFunDivExpr: " + binExpr.toString());
      return binaryNumOp(binExpr);
    }

    @Override
    public ResolveInfo visit(AlloyFunMulExpr binExpr) {
      // I think this is a * b
      System.out.println("[AlloyType] AlloyFunMulExpr: " + binExpr.toString());
      return binaryNumOp(binExpr);
    }

    @Override
    public ResolveInfo visit(AlloyFunRemExpr binExpr) {
      // I think this is a % b
      System.out.println("[AlloyType] AlloyFunRemExpr: " + binExpr.toString());
      return binaryNumOp(binExpr);
    }

    @Override
    public ResolveInfo visit(AlloyFunSubExpr binExpr) {
      // I think this is a - b
      System.out.println("[AlloyType] AlloyFunSubExpr: " + binExpr.toString());
      return binaryNumOp(binExpr);
    }

    @Override
    public ResolveInfo visit(AlloyIffExpr binExpr) {
      System.out.println("[AlloyType] AlloyIffExpr: " + binExpr.toString());
      return binaryBooleanInOut(binExpr);
    }

    @Override
    public ResolveInfo visit(AlloyImpliesExpr binExpr) {
      System.out.println("[AlloyType] AlloyImpliesExpr: " + binExpr.toString());
      return binaryBooleanInOut(binExpr);
    }

    @Override
    public ResolveInfo visit(AlloyIntersExpr binExpr) {
      System.out.println("[AlloyType] AlloyIntersExpr: " + binExpr.toString());
      ResolveInfo leftResult = this.visit(binExpr.left);
      ResolveInfo rightResult = this.visit(binExpr.right);

      // throws an error
      noArgTypes(leftResult, rightResult);
      equalTypeArities(leftResult, rightResult);
      AlloyExpr resultExpr = binExpr.rebuild(leftResult.exp, rightResult.exp);
      return new ResolveInfo(leftResult.type.intersect(rightResult.type), resultExpr);
    }

    @Override
    public ResolveInfo visit(AlloyNotEqualsExpr binExpr) {
      System.out.println("[AlloyType] AlloyNotEqualsExpr: " + binExpr.toString());
      return binaryEqualArityArgsBooleanOut(binExpr);
    }

    @Override
    public ResolveInfo visit(AlloyOrExpr binExpr) {
      System.out.println("[AlloyType] AlloyOrExpr: " + binExpr.toString());
      return binaryBooleanInOut(binExpr);
    }

    @Override
    public ResolveInfo visit(AlloyRelOvrdExpr binExpr) {
      System.out.println("[AlloyType] AlloyRelOvrdExpr: " + binExpr.toString());
      ResolveInfo leftResult = this.visit(binExpr.left);
      ResolveInfo rightResult = this.visit(binExpr.right);

      // throws an error
      noArgTypes(leftResult, rightResult);
      equalTypeArities(leftResult, rightResult);
      AlloyExpr resultExpr = binExpr.rebuild(leftResult.exp, rightResult.exp);
      return new ResolveInfo(leftResult.type, resultExpr);
    }

    @Override
    public ResolveInfo visit(AlloyReleasesExpr binExpr) {
      System.out.println("[AlloyType] AlloyReleasesExpr: " + binExpr.toString());
      return binaryBooleanInOut(binExpr);
    }

    @Override
    public ResolveInfo visit(AlloyShAExpr binExpr) {
      throw ImplementationError.notSupported("AlloyShA inside ArityVis yet: " + binExpr.toString());
    }

    @Override
    public ResolveInfo visit(AlloyShLExpr binExpr) {
      throw ImplementationError.notSupported("AlloyShL inside ArityVis yet: " + binExpr.toString());
    }

    @Override
    public ResolveInfo visit(AlloyShRExpr binExpr) {
      throw ImplementationError.notSupported("AlloyShR inside ArityVis yet: " + binExpr.toString());
    }

    @Override
    public ResolveInfo visit(AlloySinceExpr binExpr) {
      System.out.println("[AlloyType] AlloySinceExpr: " + binExpr.toString());
      return binaryBooleanInOut(binExpr);
    }

    @Override
    public ResolveInfo visit(AlloyRngRestrExpr binExpr) {
      // r :> s
      System.out.println("[AlloyType] AlloyRngRestrExpr: " + binExpr.toString());
      ResolveInfo leftResult = this.visit(binExpr.left);
      ResolveInfo rightResult = this.visit(binExpr.right);
      // throws an error
      noArgTypes(leftResult, rightResult);
      applyArity(rightResult, 1);
      AlloyExpr resultExpr = binExpr.rebuild(leftResult.exp, rightResult.exp);
      return new ResolveInfo(leftResult.type.rangeRestrict(rightResult.type), resultExpr);
    }

    @Override
    public ResolveInfo visit(AlloyUnionExpr binExpr) {
      System.out.println("[AlloyType] AlloyUnionExpr: " + binExpr.toString());
      ResolveInfo leftResult = this.visit(binExpr.left);
      ResolveInfo rightResult = this.visit(binExpr.right);

      // throws an error
      noArgTypes(leftResult, rightResult);
      equalTypeArities(leftResult, rightResult);
      AlloyExpr resultExpr = binExpr.rebuild(leftResult.exp, rightResult.exp);
      return new ResolveInfo(leftResult.type.union(rightResult.type), resultExpr);
    }

    @Override
    public ResolveInfo visit(AlloyUntilExpr binExpr) {
      System.out.println("[AlloyType] AlloyUntilExpr: " + binExpr.toString());
      return binaryBooleanInOut(binExpr);
    }

    // Unary -----------------------------------------

    // helper functions
    ResolveInfo unaryBooleanInOut(AlloyUnaryExpr unaryExpr) {
      ResolveInfo subResult = this.visit(unaryExpr.sub);
      // throws an error
      noArgTypes(subResult);
      // must have Boolean arity args
      if (!subResult.type.matches(
          AlloyUnionType.FORMULA_TYPE)) { // } && !subResult.arity.equals(UNKNOWN_ARITY)) {
        throw AlloyModelError.mustBeFormula(unaryExpr.sub.pos, unaryExpr.sub.toString());
      }
      subResult.type.restrict(AlloyUnionType.FORMULA_TYPE);
      return new ResolveInfo(AlloyUnionType.FORMULA_TYPE, unaryExpr.rebuild(subResult.exp));
    }

    ResolveInfo arityTwoInAndOut(AlloyUnaryExpr unaryExpr) {
      ResolveInfo subResult = this.visit(unaryExpr.sub);
      // throws an error
      noArgTypes(subResult);
      applyArity(subResult, 2);
      return new ResolveInfo(subResult.type, unaryExpr.rebuild(subResult.exp));
    }

    // unary visitors

    @Override
    public ResolveInfo visit(AlloyUnaryExpr unaryExpr) {
      throw AlloyModelImplError.shouldNotReach();
    }

    @Override
    public ResolveInfo visit(AlloyAfterExpr unaryExpr) {
      System.out.println("[AlloyType] AlloyAfterExpr: " + unaryExpr.toString());
      return unaryBooleanInOut(unaryExpr);
    }

    @Override
    public ResolveInfo visit(AlloyAlwaysExpr unaryExpr) {
      System.out.println("[AlloyType] AlloyAlwaysExpr: " + unaryExpr.toString());
      return unaryBooleanInOut(unaryExpr);
    }

    @Override
    public ResolveInfo visit(AlloyBeforeExpr unaryExpr) {
      System.out.println("[AlloyType] AlloyBeforeExpr: " + unaryExpr.toString());
      return unaryBooleanInOut(unaryExpr);
    }

    @Override
    public ResolveInfo visit(AlloyEventuallyExpr unaryExpr) {
      System.out.println("[AlloyType] AlloyEventuallyExpr: " + unaryExpr.toString());
      return unaryBooleanInOut(unaryExpr);
    }

    @Override
    public ResolveInfo visit(AlloyHistoricallyExpr unaryExpr) {
      return unaryBooleanInOut(unaryExpr);
    }

    @Override
    public ResolveInfo visit(AlloyNegExpr unaryExpr) {
      return unaryBooleanInOut(unaryExpr);
    }

    @Override
    public ResolveInfo visit(AlloyCardExpr unaryExpr) {
      // #R
      ResolveInfo subResult = this.visit(unaryExpr.sub);
      // throws an error
      noArgTypes(subResult);
      return new ResolveInfo(AlloyUnionType.INTEGER_TYPE, unaryExpr.rebuild(subResult.exp));
    }

    @Override
    public ResolveInfo visit(AlloyNumIntExpr unaryExpr) {
      // int[1]: turns {1} into number 1
      // TODO: not certain about this one
      System.out.println("[AlloyType] AlloyNumIntExpr: " + unaryExpr.toString());
      ResolveInfo subResult = this.visit(unaryExpr.sub);
      // throws an error
      noArgTypes(subResult);
      applyArity(subResult, 1);
      return new ResolveInfo(AlloyUnionType.INTEGER_TYPE, unaryExpr.rebuild(subResult.exp));
    }

    @Override
    public ResolveInfo visit(AlloyNumSumExpr unaryExpr) {
      // sum { x | }
      // TODO: not certain about this one
      System.out.println("[AlloyType] AlloyNumSumExpr: " + unaryExpr.toString());
      ResolveInfo subResult = this.visit(unaryExpr.sub);
      // throws an error
      noArgTypes(subResult);
      applyArity(subResult, 1);
      return new ResolveInfo(AlloyUnionType.INTEGER_TYPE, unaryExpr.rebuild(subResult.exp));
    }

    @Override
    public ResolveInfo visit(AlloyOnceExpr unaryExpr) {
      return unaryBooleanInOut(unaryExpr);
    }

    @Override
    public ResolveInfo visit(AlloyPrimeExpr unaryExpr) {
      // R'
      ResolveInfo subResult = this.visit(unaryExpr.sub);
      // throws an error
      noArgTypes(subResult);
      return new ResolveInfo(subResult.type, unaryExpr.rebuild(subResult.exp));
    }

    @Override
    public ResolveInfo visit(AlloyQtExpr unaryExpr) {
      // one X
      System.out.println("[AlloyType] AlloyQtExpr: " + unaryExpr.toString());
      ResolveInfo subResult = this.visit(unaryExpr.sub);
      // throws an error
      noArgTypes(subResult);
      // seq is weird
      if (isSeq(unaryExpr)) {
        // notUnknown(subResult);
        return new ResolveInfo(
            AlloyUnionType.INTEGER_TYPE.extend(subResult.type), unaryExpr.rebuild(subResult.exp));
      }
      return new ResolveInfo(subResult.type, unaryExpr.rebuild(subResult.exp));
    }

    @Override
    public ResolveInfo visit(AlloyReflTransClosExpr unaryExpr) {
      // *X
      System.out.println("[AlloyType] AlloyReflTransClosExpr: " + unaryExpr.toString());
      ResolveInfo subResult = this.visit(unaryExpr.sub);
      // throws an error
      noArgTypes(subResult);
      applyArity(subResult, 2);
      return new ResolveInfo(subResult.type.closureRefl(), unaryExpr.rebuild(subResult.exp));
    }

    @Override
    public ResolveInfo visit(AlloyTransClosExpr unaryExpr) {
      // ^X
      ResolveInfo subResult = this.visit(unaryExpr.sub);
      // throws an error
      noArgTypes(subResult);
      applyArity(subResult, 2);
      return new ResolveInfo(subResult.type.closure(), unaryExpr.rebuild(subResult.exp));
    }

    @Override
    public ResolveInfo visit(AlloyTransExpr unaryExpr) {
      // ~X
      ResolveInfo subResult = this.visit(unaryExpr.sub);
      // throws an error
      noArgTypes(subResult);
      applyArity(subResult, 2);
      return new ResolveInfo(subResult.type.reverse(), unaryExpr.rebuild(subResult.exp));
    }

    // expr.misc ------------------------

    @Override
    public ResolveInfo visit(AlloyBlock block) {
      System.out.println("[AlloyType] AlloyBlock: " + block.toString());
      List<AlloyExpr> newExprs = emptyList();
      if (block.exprs.size() == 1) {
        // if it is a block of size 1 then it could be a singleton set expr
        System.out.println("> Singleton set expr?");
        ResolveInfo oneR = this.visit(block.exprs.get(0));
        noArgTypes(oneR);
        return new ResolveInfo(oneR.type, new AlloyBlock(block.pos, List.of(oneR.exp)));
      } else {
        AlloyUnionType type = new AlloyUnionType();
        for (AlloyExpr e : block.exprs) {
          ResolveInfo r = this.visit(e);
          noArgTypes(r);

          if (!r.type.equals(AlloyUnionType.FORMULA_TYPE)) {
            throw AlloyModelError.mustBeFormula(e.pos, e.toString());
          }

          newExprs.add(r.exp);
          type.extend(r.type);
        }
        return new ResolveInfo(type, new AlloyBlock(block.pos, newExprs));
      }
    }

    @Override
    public ResolveInfo visit(AlloyBracketExpr bracketExpr) {
      // special case Int[..] or int[..] converts a number into an Alloy atom
      System.out.println("[AlloyType] AlloyBracketExpr: " + bracketExpr.toString());
      if (bracketExpr.expr instanceof AlloySigIntExpr || bracketExpr.expr instanceof AlloyIntExpr) {
        if (bracketExpr.exprs.size() != 1) {
          throw AlloyModelError.wrongNumberArgs(
              bracketExpr.pos, bracketExpr.toString(), 1, bracketExpr.exprs.size());
        } else {
          ResolveInfo intArgResolveInfo = this.visit(bracketExpr.exprs.get(0));
          if (!intArgResolveInfo.type.equals(AlloyUnionType.INTEGER_TYPE)) {
            throw AlloyModelError.typeMismatchPredFunCall(
                bracketExpr.pos,
                bracketExpr.expr.toString(),
                intArgResolveInfo.exp.toString(),
                AlloyUnionType.INTEGER_TYPE,
                intArgResolveInfo.type);
          } else {
            return new ResolveInfo(
                AlloyUnionType.INTEGER_TYPE,
                bracketExpr.rebuild(bracketExpr.expr, List.of(intArgResolveInfo.exp)));
          }
          // if (!intArgResolveInfo.arity.equals(ONE_ARITY)) {
          //   throw AlloyModelError.arityMismatchPredFunCall(
          //       bracketExpr.pos,
          //       bracketExpr.expr.toString(),
          //       intArgResolveInfo.exp.toString(),
          //       1,
          //       intArgResolveInfo.arity.get());
          // } else {
          //   return new ResolveInfo(
          //       ONE_ARITY, bracketExpr.rebuild(bracketExpr.expr,
          // List.of(intArgResolveInfo.exp)));
          // }
        }
      }
      // p[a,b,c]
      // (p[a])[b]
      ResolveInfo exprResult = visit(bracketExpr.expr);
      List<ResolveInfo> exprsResult = mapBy(bracketExpr.exprs, i -> this.visit(i));
      AlloyExpr resultExpr =
          new AlloyBracketExpr(bracketExpr.pos, exprResult.exp, mapBy(exprsResult, r -> r.exp));

      // notUnknown(exprResult);
      if (exprResult.argTypes.isEmpty()) {
        // exprResult is not a pred/fun call that needs args so
        // this is just a regular join
        // interpreted as c.(b.(a.p))
        AlloyUnionType rightType = exprResult.type;
        for (ResolveInfo argR : exprsResult) {
          // notUnknown(argR);
          noArgTypes(argR);
          rightType = argR.type.compose(rightType);
        }
        return new ResolveInfo(rightType, resultExpr);
      } else if (exprsResult.size() > exprResult.argTypes.size()) {
        // too many args for the pred/fun
        // can be smaller  c.b.(p[a]) is okay
        throw AlloyModelError.wrongNumberArgs(
            bracketExpr.pos,
            bracketExpr.toString(),
            exprResult.argTypes.size(),
            exprsResult.size());
      } else {
        // we know there are at least as many
        // args expected as the number provided
        // p[a,b,c]
        // (p[a])[b]
        // walk over expected argArities and exprsResults together
        Integer i = 0;
        for (AlloyUnionType argType : exprResult.argTypes) {
          noArgTypes(exprsResult.get(i));
          if (argType.equals(exprsResult.get(i).type)) {
            i++;
          } else {
            throw AlloyModelError.typeMismatchPredFunCall(
                exprsResult.get(i).exp.pos,
                bracketExpr.expr.toString(),
                exprsResult.get(i).exp.toString(),
                argType,
                exprsResult.get(i).type);
          }
        }
        // walk over arguments and domain restrict
        AlloyUnionType type = exprResult.type;
        for (ResolveInfo arg : exprsResult) {
          type = type.satisfyParam(arg.type.toBasicType());
        }
        if (i.equals(exprResult.argTypes.size())) {
          // got all the needed args
          // KENG TODO: this might be the point to check against the expected returntype
          // of the pred/fun
          /*Qname qname = new Qname();
          List<Qname> qnames = SMResolve.this.predFunQnameMatches(qname);
          List<AlloyRelationType> rTypes = mapBy(qnames, b -> new AlloyRelationType(b.getType()));
          AlloyUnionType rtype = new AlloyUnionType(rTypes);
          // we know its expected type, make sure we have a matching qname
          rtype = rtype.insersect(type);
          if (rtype.isEmpty())
            throw AlloyModelError.boundingTypeIsEmpty(bracketExpr.pos, bracketExpr.toString());
          return new ResolveInfo(rtype, resultExpr);*/
        } else {
          // still waiting for some args
          return new ResolveInfo(
              lastn(exprResult.argTypes, exprsResult.size() - i), type, resultExpr);
        }
      }
      return new ResolveInfo(exprResult.argTypes, AlloyUnionType.NONE_TYPE, resultExpr);
    }

    @Override
    public ResolveInfo visit(AlloyCphExpr comprehensionExpr) {
      // {x:X, y: Y} always means {x:one X, y: one Y}
      // no other multiplicities are allowed in a set comprehension Expr
      // each decl must be unary
      System.out.println("[AlloyType] AlloyCphExpr: " + comprehensionExpr.toString());
      AlloyUnionType declsType = new AlloyUnionType();
      List<AlloyDecl> newDecls = new ArrayList<AlloyDecl>();
      // these decls can never be an empty list
      for (AlloyDecl ds : comprehensionExpr.decls) {
        ResolveInfo dResult = this.visit(ds.expr);
        dResult.type.applyArity(1);
        if (ds.mul.isPresent() && !ds.mul.get().equals(AlloyQtEnum.ONE))
          throw AlloyModelError.mulOfDeclMustBeOne(ds.pos, ds.toString());
        // declsArity += ds.qnames.size();
        // KSE_FIGURE_OUT: you need logic here to construct type, but idk what rn
        // declsType.extend(ds.qnames.type); // it's not this
        newDecls.add(ds.rebuild(AlloyQtEnum.ONE, dResult.exp));
        for (AlloyDecl d : ds.expand()) {
          localPush(nameSpaceQname(SMResolve.this.nameSpace, d.getName()), dResult.type);
        }
      }
      // check AA's behavior to see if it errors for higher order inputs

      AlloyExpr bodyExpr;
      if (comprehensionExpr.body.isPresent()) {

        ResolveInfo bodyResult = this.visit(comprehensionExpr.body.get());
        bodyExpr = bodyResult.exp;
        if (bodyResult.type != AlloyUnionType.FORMULA_TYPE) {
          throw AlloyModelError.mustBeFormula(
              comprehensionExpr.pos,
              comprehensionExpr.body.toString() + " of arity " + bodyResult.type.getArity());
        }

      } else {
        bodyExpr = null;
      }

      // take them off the stack
      for (AlloyDecl d : comprehensionExpr.decls) {
        for (AlloyDecl dd : d.expand()) localPop();
      }
      return new ResolveInfo(
          AlloyUnionType.NONE_TYPE, new AlloyCphExpr(comprehensionExpr.pos, newDecls, bodyExpr));
    }

    @Override
    public ResolveInfo visit(AlloyDecl declExpr) {
      System.out.println("[AlloyType] AlloyDecl: " + declExpr.toString());
      ResolveInfo typeResult = this.visit(declExpr.expr);
      AlloyUnionType typeType = typeResult.type;
      AlloyExpr newExpr = typeResult.exp;
      AlloyDecl newDecl = null;
      // notUnknown(typeResult);
      // x: <emptymul> "seq A" is allowed
      if (declExpr.mul.isEmpty() && !isSeq(newExpr)) {
        // setting default
        if (typeType.getArity() == 1) {
          // default: if arity of declExpr is ONE
          // then mul is ONE
          newDecl = declExpr.rebuild(AlloyQtEnum.ONE, newExpr);
        } else {
          // default: if arity of declExpr is not ONE
          // then mul is SET
          newDecl = declExpr.rebuild(AlloyQtEnum.SET, newExpr);
        }
      } else {
        // mul has already been set or its newExpr is seq
        newDecl = declExpr.rebuild(newExpr);
      }
      if (isSeqDecl(declExpr) || isSeq(newExpr)) {
        // seq X is really Int -> X
        typeType = AlloyUnionType.INTEGER_TYPE.extend(typeType);
      }
      // TODO: checking with Jack is mul of SEQ is empty?
      if (!newDecl.mul.isEmpty()) {
        // TODO: not sure what the purpose of this is?
        if (newDecl.mul.get().equals(AlloyQtEnum.ONE) && typeType.getArity() != 1) {
          throw AlloyModelError.mustBeUnary(declExpr.pos, declExpr.toString());
        }
      }

      return new ResolveInfo(typeType, newDecl);
    }

    @Override
    public ResolveInfo visit(AlloyIteExpr iteExpr) {

      System.out.println("[AlloyType] AlloyIteExpr: " + iteExpr.toString());
      ResolveInfo condResult = this.visit(iteExpr.cond);
      ResolveInfo conseqResult = this.visit(iteExpr.conseq);
      ResolveInfo altResult = this.visit(iteExpr.alt);
      if (condResult.type != AlloyUnionType.FORMULA_TYPE) {
        throw AlloyModelError.mustBeFormula(iteExpr.pos, condResult.exp.toString());
      }

      return new ResolveInfo(
          conseqResult.type.union(altResult.type),
          iteExpr.rebuild(condResult.exp, conseqResult.exp, altResult.exp));
    }

    @Override
    public ResolveInfo visit(AlloyLetExpr letExpr) {

      System.out.println("[AlloyType] AlloyLetExpr: " + letExpr.toString());
      List<AlloyLetExpr.AlloyLetAsn> newAsns = new ArrayList<AlloyLetExpr.AlloyLetAsn>();
      for (AlloyLetExpr.AlloyLetAsn l : letExpr.asns) {
        ResolveInfo lResult = this.visit(l.expr);
        // System.out.println(lResult.toString());
        newAsns.add(new AlloyLetExpr.AlloyLetAsn(l.pos, l.qname, lResult.exp));
        localPush(nameSpaceQname(SMResolve.this.nameSpace, l.getName()), lResult.type);
        // System.out.println("local arities: " + localArities.toString());
      }
      ResolveInfo bodyResult = this.visit(letExpr.body);
      // take them off the stack
      for (AlloyLetExpr.AlloyLetAsn l : letExpr.asns) {
        localPop();
      }
      return new ResolveInfo(
          bodyResult.type, new AlloyLetExpr(letExpr.pos, newAsns, bodyResult.exp));
    }

    @Override
    public ResolveInfo visit(AlloyQuantificationExpr quantificationExpr) {

      System.out.println("[AlloyType] AlloyQuantificationExpr: " + quantificationExpr.toString());
      List<AlloyDecl> newDecls = new ArrayList<AlloyDecl>();
      for (AlloyDecl ds : quantificationExpr.decls) {
        // x,y:expr
        for (AlloyDecl d : ds.expand()) {
          ResolveInfo dResult = this.visit(ds.expr);
          dResult.type.applyArity(1);
          if (dResult.type.isEmpty()) { // !(dResult.arity.equals(UNKNOWN_ARITY) || )) {
            // higher order warning
            Reporter.INSTANCE.addWarning(
                new WarningUser(
                    ds.pos,
                    dResult.type.toString()
                        + "Declaration has no overload in which arity is 1: "
                        + ds.toString()));
          }
          // x,y: resolvedExpr
          newDecls.add(((AlloyDecl) ds.rebuild(dResult.exp)));
          localPush(nameSpaceQname(SMResolve.this.nameSpace, d.getName()), dResult.type);
        }
      }

      ResolveInfo bodyResult = this.visit(quantificationExpr.body);
      if (!bodyResult.type.equals(
          AlloyUnionType.FORMULA_TYPE)) // !bodyResult.arity.equals(UNKNOWN_ARITY) && )
      throw AlloyModelError.mustBeFormula(
            quantificationExpr.pos, quantificationExpr.body.toString());

      // take them off the stack
      for (AlloyDecl ds : quantificationExpr.decls) {
        for (AlloyDecl d : ds.expand()) {
          localPop();
        }
      }
      return new ResolveInfo(
          AlloyUnionType.FORMULA_TYPE,
          new AlloyQuantificationExpr(
              quantificationExpr.pos, quantificationExpr.quant, newDecls, bodyResult.exp));
    }

    @Override
    public ResolveInfo visit(AlloyParenExpr parenExpr) {
      System.out.println("[AlloyType] AlloyParenExpr: " + parenExpr.toString());
      ResolveInfo subResult = visit(parenExpr.sub);
      return new ResolveInfo(
          subResult.argTypes, subResult.type, new AlloyParenExpr(parenExpr.pos, subResult.exp));
    }

    // expr.var ----------------------------

    @Override
    public ResolveInfo visit(AlloyVarExpr varExpr) {
      System.out.println(varExpr.toString() + " of class " + varExpr.getClass().getName());
      throw AlloyModelImplError.shouldNotReach();
    }

    @Override
    public ResolveInfo visit(AlloyQnameExpr varExpr) {
      // local lookup takes precedence
      System.out.println("[AlloyType] AlloyQnameExpr: " + varExpr.toString());
      AlloyUnionType t = localLookup(unknownQname(varExpr.getName()));
      if (!t.isEmpty()) return new ResolveInfo(t, varExpr);
      if (varExpr.kind == Kind.FIELD) {
        // already fully resolved
        // varExpr has the qname of the form "nameSpace/sigParentName/fieldName"
        // as in "this/A/f"
        // must exist
        // make it [this,A,f] so we can lookup its arity
        Qname qname = alloyQnameExprToQname((AlloyQnameExpr) varExpr);
        return new ResolveInfo(SMResolve.this.fieldType(qname), varExpr);
      }
      // this qname may have UNKNOWN_NAMESPACE in it and should only be used for lookups
      Qname qname = unknownQname(varExpr.getName());
      // KENG TODO: sigs don't have priority over fields in disambiguation so order of ite
      // needs fixing
      // System.out.println("looking up2: " + varExpr.toString());
      List<Qname> sigMatches = SMResolve.this.sigQnameMatches(qname, this.nameSpaceWithin);
      List<Qname> fieldMatches = SMResolve.this.fieldQnameMatches(qname, this.nameSpaceWithin);
      List<Qname> predFunMatches = SMResolve.this.predFunQnameMatches(qname, this.nameSpaceWithin);
      // KENG: in order to ensure that incorrect resolutions are not chosen
      // throw an error now if it is overloaded between all three of sigs/fields/predFuns
      if (sigMatches.size() + fieldMatches.size() + predFunMatches.size() > 1) {
        System.out.println("sigs options: " + sigMatches.toString());
        System.out.println("field options: " + fieldMatches.toString());
        System.out.println("predFuns options: " + predFunMatches.toString());
        throw AlloyModelError.cannotResolveOverloadedName(varExpr.pos, varExpr.toString());
      }
      // after this max one of the cases below will work

      if (SMResolve.this.isSig(qname, this.nameSpaceWithin)) {
        // System.out.println("looking up3: " + varExpr.toString());
        // KENG NOTE: I'm picking one for now
        List<Qname> qnames = SMResolve.this.sigQnameMatches(qname, this.nameSpaceWithin);
        System.out.println("> Qnames are: " + qnames.toString());
        // List<AlloyRelationType> rTypes = mapBy(qnames, b -> new AlloyRelationType(b.type));
        // chosen = SMResolve.this.sigQnameMatches(qname, this.nameSpaceWithin).get(0);
        // KENG TODO may be multiple matches in different namespaces
        // for now I'm just saying the arity is 1
        /*return new ResolveInfo(
        new AlloyUnionType(rTypes), qnames.get(0).toAlloyExpr(varExpr.pos, Kind.SIG));*/
        return new ResolveInfo(
            AlloyUnionType.NONE_TYPE, qnames.get(0).toAlloyExpr(varExpr.pos, Kind.SIG));
      } else if (SMResolve.this.isField(qname, this.nameSpaceWithin)) {
        // KENG NOTE: I'm picking one for now
        List<Qname> qnames = SMResolve.this.fieldQnameMatches(qname, this.nameSpaceWithin);
        List<Qname> finalQnames = emptyList();

        if (SMResolve.this.sigParentOfField.isPresent()) {
          // we are checking a bounding expression of a field
          // any field used must be within this sig
          // it is allowed but the arity is not -1 the arity returned from the
          // fieldTable
          // the isFieldResolved makes us disallow use before declare of fields in the
          // same sig
          for (Qname name : qnames) {
            if (!SMResolve.this.isFieldResolved(name)) {
              throw AlloyModelError.unknownName(varExpr.pos, varExpr.toString());
            } else if (SMResolve.this.sigParentOfField.get().equals(name.sigParent)) {
              throw AlloyModelError.cannotRefFieldInBoundingExprOutsideOfItsSig(
                  varExpr.getName(), SMResolve.this.sigParentOfField.get().fullName());
            } else {
              // if symbol has same parent sig as the field we are checking
              // implicitly the sigParent is already dot joined to the fieldName so we
              // subtract 1
              finalQnames.add(name); // KSE: remove first column
              // return new ResolveInfo(
              //         SMResolve.this.fieldArity(name).map(b -> b - 1),
              //         name.toAlloyExpr(varExpr.pos, Kind.FIELD));
            }
          }
        } else {
          // System.out.println("looking up5: " + varExpr.toString());
          // sigParent is absent meaning we are not checking a bounding
          // expression of a field
          // KENG NOTE: I'm picking one for now
          finalQnames = SMResolve.this.fieldQnameMatches(qname, this.nameSpaceWithin);
          // return new ResolveInfo(
          //    SMResolve.this.fieldArity(chosen), chosen.toAlloyExpr(varExpr.pos, Kind.FIELD));
        }

        System.out.println(
            "How do you want to handle a field in this case? Here it is: " + varExpr.toString());
        return new ResolveInfo(
            AlloyUnionType.NONE_TYPE, qnames.get(0).toAlloyExpr(varExpr.pos, Kind.FIELD));
        /*List<AlloyRelationType> rTypes = finalQnames.map(b -> new AlloyRelationType(b.type));
        return new ResolveInfo(
            new AlloyUnionType(rTypes), finalQnames.get(0).toAlloyExpr(varExpr.pos, Kind.FIELD));*/
      } else if (SMResolve.this.usePredFun && (SMResolve.this.isPredFun(qname))) {
        // System.out.println("looking up6: " + varExpr.toString());
        // KENG NOTE: I'm picking one for now
        List<Qname> qnames = SMResolve.this.predFunQnameMatches(qname, this.nameSpaceWithin);
        List<AlloyRelationType> rTypes = emptyList();
        for (Qname q : qnames) {
          Optional<AlloyRelationType> returnType = SMResolve.this.predFunReturnType(q);
          if (returnType.isPresent()) {
            rTypes.add(returnType.get());
          }
        }
        if (rTypes.size() == 0) {
          throw AlloyModelError.unknownName(varExpr.pos, varExpr.toString());
        }
        return new ResolveInfo(
            new AlloyUnionType(rTypes), qnames.get(0).toAlloyExpr(varExpr.pos, Kind.PREDFUN));
      } else {
        throw AlloyModelError.unknownName(varExpr.pos, varExpr.toString());
      }
    }

    @Override
    public ResolveInfo visit(AlloyIdenExpr varExpr) {
      System.out.println("[AlloyType] AlloyIdenExpr: " + varExpr.toString());
      return new ResolveInfo(AlloyUnionType.IDEN_TYPE, varExpr); // KSE: univ->univ (kind of)
    }

    @Override
    public ResolveInfo visit(AlloyUnivExpr varExpr) {
      System.out.println("[AlloyType] AlloyUnivExpr: " + varExpr.toString());
      return new ResolveInfo(AlloyUnionType.UNIV_TYPE, varExpr);
    }

    @Override
    public ResolveInfo visit(AlloyNoneExpr varExpr) {
      System.out.println("[AlloyType] AlloyNoneExpr: " + varExpr.toString());
      return new ResolveInfo(AlloyUnionType.NONE_TYPE, varExpr);
    }

    @Override
    public ResolveInfo visit(AlloyFunNextExpr varExpr) {
      System.out.println("[AlloyType] AlloyFunNextExpr: " + varExpr.toString());
      return new ResolveInfo(varExpr.getBoundingType(), varExpr);
    }

    @Override
    public ResolveInfo visit(AlloyAtNameExpr varExpr) {
      System.out.println("[AlloyType] AlloyAtNameExpr: " + varExpr.toString());
      throw AssumptionError.atNotAllowed(varExpr.pos, varExpr.toString());
    }

    @Override
    public ResolveInfo visit(AlloyThisExpr varExpr) {
      System.out.println("[AlloyType] AlloyThisExpr: " + varExpr.toString());
      throw AssumptionError.thisNotAllowed(varExpr.pos, varExpr.toString());
    }

    @Override
    public ResolveInfo visit(AlloyFunMaxExpr varExpr) {
      System.out.println("[AlloyType] AlloyFunMaxExpr: " + varExpr.toString());
      return new ResolveInfo(AlloyUnionType.INTEGER_TYPE, varExpr);
    }

    @Override
    public ResolveInfo visit(AlloyFunMinExpr varExpr) {
      System.out.println("[AlloyType] AlloyFunMinExpr: " + varExpr.toString());
      return new ResolveInfo(AlloyUnionType.INTEGER_TYPE, varExpr);
    }

    @Override
    public ResolveInfo visit(AlloyPredTotOrdExpr varExpr) {
      System.out.println("[AlloyType] AlloyPredTotOrdExprExpr: " + varExpr.toString());
      System.out.println(varExpr.toString());
      return new ResolveInfo(AlloyUnionType.FORMULA_TYPE, varExpr);
    }

    @Override
    public ResolveInfo visit(AlloyNumExpr varExpr) {
      System.out.println("[AlloyType] AlloyNumExpr: " + varExpr.toString());
      System.out.println(varExpr.toString());
      return new ResolveInfo(AlloyUnionType.INTEGER_TYPE, varExpr);
    }

    @Override
    public ResolveInfo visit(AlloyIntExpr varExpr) {
      System.out.println("[AlloyType] AlloyIntExpr: " + varExpr.toString());
      return new ResolveInfo(AlloyUnionType.INTEGER_TYPE, varExpr);
    }

    @Override
    public ResolveInfo visit(AlloySigIntExpr varExpr) {
      System.out.println("[AlloyType] AlloySigIntExpr: " + varExpr.toString());
      return new ResolveInfo(AlloyUnionType.INTEGER_TYPE, varExpr);
    }

    @Override
    public ResolveInfo visit(AlloyStringExpr varExpr) {
      System.out.println("[AlloyType] AlloyStringExpr: " + varExpr.toString());
      // KSE_TODO
      return new ResolveInfo(AlloyUnionType.NONE_TYPE, varExpr);
    }
  }
}
