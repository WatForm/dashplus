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
import ca.uwaterloo.watform.alloyast.AlloyStrings.Kind;
import ca.uwaterloo.watform.alloyast.AssumptionError;
import ca.uwaterloo.watform.alloyast.expr.AlloyExpr;
import ca.uwaterloo.watform.alloyast.expr.binary.*;
import ca.uwaterloo.watform.alloyast.expr.misc.*;
import ca.uwaterloo.watform.alloyast.expr.unary.*;
import ca.uwaterloo.watform.alloyast.expr.var.*;
import ca.uwaterloo.watform.alloyexprvisitor.AlloyExprVis;
// import ca.uwaterloo.watform.dashast.dashref.DashRef;
import ca.uwaterloo.watform.utils.ImplementationError;
import ca.uwaterloo.watform.utils.Reporter;
import ca.uwaterloo.watform.utils.Reporter.WarningUser;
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
      this.resolveSMImports(); // check sig names substituted for parameters
      // will be used in expressions
      this.resolveSMFields(this::resolve1);
      this.resolveSMPredFuns(this::resolve1, this::resolve2);
      this.resolveSMConstraints(this::resolve2);
      this.resolveSMCmds(this::resolve2);
    }
  }

  /**
   * Derive the arrow checks for a candidate drawn from this resolved declaration's domain.
   * Binding cardinality is carried by decl.mul. Evaluate the result in the lexical environment
   * of the bound with the candidate available. Compatible model copies can use the same tree.
   */
  public Optional<AlloyExpr> candidateRestriction(AlloyDecl decl, AlloyExpr candidate) {
    return ArrowMultiplicity.restriction(candidate, decl.expr, Set.of());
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
        resolveVis.localPush(nameSpaceQname(nameSpace, d.getName()), dResult.arity);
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
        resolveVis.localPush(nameSpaceQname(nameSpace, d.getName()), dResult.arity);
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
      this.localArities = new ArrayDeque<>();
      this.nameSpaceWithin = nameSpaceWithin;
    }

    // need a context of arities for let expressions, quantified variables, etc.
    // needs to be a stack to pop vars on and off
    private Deque<Map.Entry<Qname, Optional<Integer>>> localArities;

    // namespace for these is THIS_NAMESPACE
    private void localPush(Qname qname, Optional<Integer> value) {
      localArities.push(new AbstractMap.SimpleEntry<>(qname, value));
      // System.out.println("local push of: " + qname.toString());
      // System.out.println(localArities);
    }

    private void localPop() {
      localArities.pop();
    }

    private Optional<Integer> localLookup(Qname qname) {
      for (Map.Entry<Qname, Optional<Integer>> entry : localArities) {
        Qname q = entry.getKey();
        if (q.name.equals(qname.name)
            & (qname.nameSpace.equals(UNKNOWN_NAMESPACE) || q.nameSpace.equals(qname.nameSpace))) {
          return entry.getValue(); // first match = most recent
        }
      }
      return Optional.empty();
    }

    // the following are used outside this arity checker for fun/pred paragraphs
    // for use by a predicate or function paragraphs in Alloy
    // it has local decls
    public void localEnvPush(List<AlloyDecl> decls) {
      for (AlloyDecl d : decls) {
        for (AlloyDecl dd : d.expand()) {
          ResolveInfo dResult = this.visit(dd.expr);
          localPush(nameSpaceQname(LOCAL_NAMESPACE, dd.getName()), dResult.arity);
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

    private void noArgArities(ResolveInfo leftResult, ResolveInfo rightResult) {
      if (!leftResult.argArities.isEmpty() || (!rightResult.argArities.isEmpty()))
        throw AlloyModelError.mustBeDotOrBoxJoin(leftResult.exp.pos, leftResult.exp.toString());
    }

    private void noArgArities(ResolveInfo result) {
      if (!result.argArities.isEmpty())
        throw AlloyModelError.mustBeDotOrBoxJoin(result.exp.pos, result.exp.toString());
    }

    private void equalArities(ResolveInfo leftResult, ResolveInfo rightResult) {
      if (!leftResult.arity.equals(rightResult.arity)) {
        // && !leftResult.arity.equals(UNKNOWN_ARITY)
        // && !rightResult.arity.equals(UNKNOWN_ARITY)) {
        // arity mismatch error
        throw AlloyModelError.arityMismatch(
            leftResult.exp.pos,
            leftResult.exp.toString() + "(" + Integer.toString(leftResult.arity.get()) + ")",
            rightResult.exp.toString() + "(" + Integer.toString(rightResult.arity.get()) + ")");
      }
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
      noArgArities(leftResult, rightResult);
      // must have Boolean arity args
      if (!leftResult.arity.equals(ONE_ARITY)) { // && !leftResult.arity.equals(UNKNOWN_ARITY)) {
        throw AlloyModelError.mustBeFormula(binExpr.left.pos, binExpr.left.toString());
      } else if (!rightResult.arity.equals(ONE_ARITY)) {
        // && !rightResult.arity.equals(UNKNOWN_ARITY)) {
        throw AlloyModelError.mustBeFormula(binExpr.right.pos, binExpr.right.toString());
      }

      AlloyExpr resultExpr = binExpr.rebuild(leftResult.exp, rightResult.exp);
      return new ResolveInfo(ONE_ARITY, resultExpr);
    }

    ResolveInfo binaryEqualArityArgsBooleanOut(AlloyBinaryExpr binExpr) {
      ResolveInfo leftResult = this.visit(binExpr.left);
      ResolveInfo rightResult = this.visit(binExpr.right);

      // throws an error
      noArgArities(leftResult, rightResult);
      equalArities(leftResult, rightResult);
      AlloyExpr resultExpr = binExpr.rebuild(leftResult.exp, rightResult.exp);
      return new ResolveInfo(ONE_ARITY, resultExpr);
    }

    ResolveInfo binaryEqualArityArgsSameOut(AlloyBinaryExpr binExpr) {
      ResolveInfo leftResult = this.visit(binExpr.left);
      ResolveInfo rightResult = this.visit(binExpr.right);

      // throws an error
      noArgArities(leftResult, rightResult);
      equalArities(leftResult, rightResult);
      AlloyExpr resultExpr = binExpr.rebuild(leftResult.exp, rightResult.exp);
      return new ResolveInfo(leftResult.arity, resultExpr);
    }

    ResolveInfo binaryNumOp(AlloyBinaryExpr binExpr) {
      ResolveInfo leftResult = this.visit(binExpr.left);
      ResolveInfo rightResult = this.visit(binExpr.right);
      AlloyExpr resultExpr = binExpr.rebuild(leftResult.exp, rightResult.exp);
      if (!leftResult.arity.equals(ONE_ARITY))
        throw AlloyModelError.mustBeUnary(binExpr.left.pos, binExpr.left.toString());
      else if (!rightResult.arity.equals(ONE_ARITY))
        throw AlloyModelError.mustBeUnary(binExpr.right.pos, binExpr.right.toString());
      else return new ResolveInfo(ONE_ARITY, resultExpr);
    }

    // binary expression visitors

    @Override
    public ResolveInfo visit(AlloyBinaryExpr binExpr) {
      // System.out.println(binExpr.getClass().toString());
      throw AlloyModelImplError.shouldNotReach();
    }

    @Override
    public ResolveInfo visit(AlloyAndExpr binExpr) {
      return binaryBooleanInOut(binExpr);
    }

    @Override
    public ResolveInfo visit(AlloyArrowExpr binExpr) {
      // this is the only binExpr that needs default multiplicities added
      // if there is no mul provided, default is SET regardless of arity of args

      ResolveInfo leftResult = this.visit(binExpr.left);
      ResolveInfo rightResult = this.visit(binExpr.right);

      // throws an error
      noArgArities(leftResult, rightResult);

      // Every arrow requires positive-arity operands, including arrows without annotations.
      // Direct Qt wrappers are unsupported operands (SEQ needs separate semantic handling).
      if (leftResult.arity.get() < 1
          || rightResult.arity.get() < 1
          || ArrowMultiplicity.unparenthesize(binExpr.left) instanceof AlloyQtExpr
          || ArrowMultiplicity.unparenthesize(binExpr.right) instanceof AlloyQtExpr)
        throw AlloyModelError.arrowOperandsRequired(binExpr.pos, binExpr.toString());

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
      return new ResolveInfo(
          Optional.of(leftResult.arity.get() + rightResult.arity.get()), resultExp);
      // }
    }

    @Override
    public ResolveInfo visit(AlloyCmpExpr binExpr) {
      ResolveInfo leftResult = this.visit(binExpr.left);
      if (binExpr.comp == AlloyCmpExpr.Comp.IN) return resolveSubset(binExpr, leftResult);
      ResolveInfo rightResult = this.visit(binExpr.right);

      // throws an error
      noArgArities(leftResult, rightResult);
      AlloyExpr resultExpr = binExpr.rebuild(leftResult.exp, rightResult.exp);
      // must be numbers
      if (!leftResult.arity.equals(ONE_ARITY)) {
        System.out.println("resolving in: " + binExpr.toString());
        System.out.println("arity of left is: " + leftResult.arity.toString());
        throw AlloyModelError.mustBeUnary(binExpr.left.pos, binExpr.left.toString());
      } else if (!rightResult.arity.equals(ONE_ARITY))
        throw AlloyModelError.mustBeUnary(binExpr.right.pos, binExpr.right.toString());
      else return new ResolveInfo(ONE_ARITY, resultExpr); // Boolean
    }

    private ResolveInfo resolveSubset(AlloyCmpExpr comparison, ResolveInfo left) {
      // A single leading multiplicity wrapper (through parentheses) is a bound annotation here.
      // Resolve the underlying relation, whose arity may be greater than one.
      AlloyExpr bound = comparison.right;
      AlloyQtExpr multiplicity = null;
      while (true) {
        if (bound instanceof AlloyParenExpr paren) {
          bound = paren.sub;
        } else if (bound instanceof AlloyQtExpr qt && AlloyQtEnum.MUL.contains(qt.qt)) {
          if (multiplicity != null)
            throw AlloyModelError.multipleSubsetMultiplicities(qt.pos, comparison.right.toString());
          multiplicity = qt;
          bound = qt.sub;
        } else break;
      }
      if (multiplicity == null) bound = comparison.right;
      ResolveInfo right = this.visit(bound);
      noArgArities(left, right);
      equalArities(left, right);
      AlloyCmpExpr membership =
          new AlloyCmpExpr(comparison.pos, left.exp, false, comparison.comp, right.exp);
      AlloyExpr result = membership;
      if (ArrowMultiplicity.unparenthesize(right.exp) instanceof AlloyArrowExpr) {
        Set<String> enclosingNames = new HashSet<>();
        localArities.forEach(entry -> enclosingNames.add(entry.getKey().name));
        result = ArrowMultiplicity.lower(membership, enclosingNames);
      }
      // Membership comes first; existing three-valued conjunction handles cardinality next.
      if (multiplicity != null && multiplicity.qt != AlloyQtEnum.SET)
        result = new AlloyAndExpr(comparison.pos, result, multiplicity.rebuild(left.exp));
      // 'not in' negates subset membership and the cardinality condition together.
      if (comparison.neg) result = new AlloyNegExpr(comparison.pos, result);
      return new ResolveInfo(ONE_ARITY, result);
    }

    @Override
    public ResolveInfo visit(AlloyDiffExpr binExpr) {
      // R - S
      return binaryEqualArityArgsSameOut(binExpr);
    }

    @Override
    public ResolveInfo visit(AlloyDomRestrExpr binExpr) {
      // s <: r
      ResolveInfo leftResult = this.visit(binExpr.left);
      ResolveInfo rightResult = this.visit(binExpr.right);
      // throws an error
      noArgArities(leftResult, rightResult);
      if (!leftResult.arity.equals(ONE_ARITY)) {
        throw AlloyModelError.mustBeUnary(binExpr.left.pos, binExpr.left.toString());
      }
      Optional<Integer> returnArity = Optional.of(rightResult.arity.get());
      AlloyExpr resultExpr = binExpr.rebuild(leftResult.exp, rightResult.exp);
      return new ResolveInfo(returnArity, resultExpr);
    }

    @Override
    public ResolveInfo visit(AlloyDotExpr binExpr) {
      // a.b
      // b could be a pred/fun call means b[a]
      ResolveInfo leftResult = this.visit(binExpr.left);
      ResolveInfo rightResult = this.visit(binExpr.right);
      AlloyExpr resultExpr = binExpr.rebuild(leftResult.exp, rightResult.exp);
      if (!leftResult.argArities.isEmpty())
        throw AlloyModelError.missingArgsToPredFunCall(binExpr.left.pos, binExpr.left.toString());
      // KENG TODO: somewhere in here perhaps to check against return type of pred/fun if
      // it is a pred/fun call
      if (rightResult.argArities.isEmpty()) {
        // b is not a pred/fun call
        // notUnknown(leftResult);
        // notUnknown(rightResult);
        Optional<Integer> returnArity =
            Optional.of(leftResult.arity.get() + rightResult.arity.get() - 2);
        return new ResolveInfo(returnArity, resultExpr);
      } else {
        // a.b where b is a fun or pred so "a" is the arg to the fun/pred
        if (leftResult.arity.equals(rightResult.argArities.get(0))) {
          // go up to look for another argument if needed
          return new ResolveInfo(tail(rightResult.argArities), rightResult.arity, resultExpr);
        } else {
          throw AlloyModelError.arityMismatchPredFunCall(
              binExpr.left.pos,
              binExpr.right.toString(),
              binExpr.left.toString(),
              rightResult.argArities.get(0).get(),
              leftResult.arity.get());
        }
      }
    }

    @Override
    public ResolveInfo visit(AlloyEqualsExpr binExpr) {
      return binaryEqualArityArgsBooleanOut(binExpr);
    }

    @Override
    public ResolveInfo visit(AlloyFunAddExpr binExpr) {
      // I think this is a + b
      return binaryNumOp(binExpr);
    }

    @Override
    public ResolveInfo visit(AlloyFunDivExpr binExpr) {
      // I think this is a / b
      return binaryNumOp(binExpr);
    }

    @Override
    public ResolveInfo visit(AlloyFunMulExpr binExpr) {
      // I think this is a * b
      return binaryNumOp(binExpr);
    }

    @Override
    public ResolveInfo visit(AlloyFunRemExpr binExpr) {
      // I think this is a % b
      return binaryNumOp(binExpr);
    }

    @Override
    public ResolveInfo visit(AlloyFunSubExpr binExpr) {
      // I think this is a - b
      return binaryNumOp(binExpr);
    }

    @Override
    public ResolveInfo visit(AlloyIffExpr binExpr) {
      return binaryBooleanInOut(binExpr);
    }

    @Override
    public ResolveInfo visit(AlloyImpliesExpr binExpr) {
      return binaryBooleanInOut(binExpr);
    }

    @Override
    public ResolveInfo visit(AlloyIntersExpr binExpr) {
      return binaryEqualArityArgsSameOut(binExpr);
    }

    @Override
    public ResolveInfo visit(AlloyNotEqualsExpr binExpr) {
      return binaryEqualArityArgsBooleanOut(binExpr);
    }

    @Override
    public ResolveInfo visit(AlloyOrExpr binExpr) {
      return binaryBooleanInOut(binExpr);
    }

    @Override
    public ResolveInfo visit(AlloyRelOvrdExpr binExpr) {
      return binaryEqualArityArgsSameOut(binExpr);
    }

    @Override
    public ResolveInfo visit(AlloyReleasesExpr binExpr) {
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
      return binaryBooleanInOut(binExpr);
    }

    @Override
    public ResolveInfo visit(AlloyRngRestrExpr binExpr) {
      // r :> s
      ResolveInfo leftResult = this.visit(binExpr.left);
      ResolveInfo rightResult = this.visit(binExpr.right);
      // throws an error
      noArgArities(leftResult, rightResult);
      if (!rightResult.arity.equals(ONE_ARITY)) {
        throw AlloyModelError.mustBeUnary(binExpr.left.pos, binExpr.left.toString());
      }
      Optional<Integer> returnArity = Optional.of(leftResult.arity.get());
      AlloyExpr resultExpr = binExpr.rebuild(leftResult.exp, rightResult.exp);
      return new ResolveInfo(returnArity, resultExpr);
    }

    @Override
    public ResolveInfo visit(AlloyUnionExpr binExpr) {
      return binaryEqualArityArgsSameOut(binExpr);
    }

    @Override
    public ResolveInfo visit(AlloyUntilExpr binExpr) {
      return binaryBooleanInOut(binExpr);
    }

    // Unary -----------------------------------------

    // helper functions
    ResolveInfo unaryBooleanInOut(AlloyUnaryExpr unaryExpr) {
      ResolveInfo subResult = this.visit(unaryExpr.sub);
      // throws an error
      noArgArities(subResult);
      // must have Boolean arity args
      if (!subResult.arity.equals(ONE_ARITY)) { // } && !subResult.arity.equals(UNKNOWN_ARITY)) {
        throw AlloyModelError.mustBeFormula(unaryExpr.sub.pos, unaryExpr.sub.toString());
      }
      return new ResolveInfo(ONE_ARITY, unaryExpr.rebuild(subResult.exp));
    }

    ResolveInfo arityTwoInAndOut(AlloyUnaryExpr unaryExpr) {
      ResolveInfo subResult = this.visit(unaryExpr.sub);
      // throws an error
      noArgArities(subResult);
      if (!subResult.arity.equals(TWO_ARITY))
        throw AlloyModelError.mustBeBinary(unaryExpr.sub.pos, unaryExpr.sub.toString());
      return new ResolveInfo(TWO_ARITY, unaryExpr.rebuild(subResult.exp));
    }

    // unary visitors

    @Override
    public ResolveInfo visit(AlloyUnaryExpr unaryExpr) {
      throw AlloyModelImplError.shouldNotReach();
    }

    @Override
    public ResolveInfo visit(AlloyAfterExpr unaryExpr) {
      return unaryBooleanInOut(unaryExpr);
    }

    @Override
    public ResolveInfo visit(AlloyAlwaysExpr unaryExpr) {
      return unaryBooleanInOut(unaryExpr);
    }

    @Override
    public ResolveInfo visit(AlloyBeforeExpr unaryExpr) {
      return unaryBooleanInOut(unaryExpr);
    }

    @Override
    public ResolveInfo visit(AlloyEventuallyExpr unaryExpr) {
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
      noArgArities(subResult);
      return new ResolveInfo(ONE_ARITY, unaryExpr.rebuild(subResult.exp));
    }

    @Override
    public ResolveInfo visit(AlloyNumIntExpr unaryExpr) {
      // int[1]: turns {1} into number 1
      // TODO: not certain about this one
      ResolveInfo subResult = this.visit(unaryExpr.sub);
      // throws an error
      noArgArities(subResult);
      if (subResult.arity.equals(ONE_ARITY)) {
        return new ResolveInfo(ONE_ARITY, unaryExpr.rebuild(subResult.exp));
      } else throw AlloyModelError.mustBeUnary(unaryExpr.sub.pos, unaryExpr.sub.toString());
    }

    @Override
    public ResolveInfo visit(AlloyNumSumExpr unaryExpr) {
      // sum { x | }
      // TODO: not certain about this one
      ResolveInfo subResult = this.visit(unaryExpr.sub);
      // throws an error
      noArgArities(subResult);
      if (subResult.arity.equals(ONE_ARITY))
        return new ResolveInfo(ONE_ARITY, unaryExpr.rebuild(subResult.exp));
      else throw AlloyModelError.mustBeUnary(unaryExpr.sub.pos, unaryExpr.sub.toString());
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
      noArgArities(subResult);
      return new ResolveInfo(subResult.arity, unaryExpr.rebuild(subResult.exp));
    }

    @Override
    public ResolveInfo visit(AlloyQtExpr unaryExpr) {
      // one X
      ResolveInfo subResult = this.visit(unaryExpr.sub);
      // throws an error
      noArgArities(subResult);
      // seq is weird
      if (isSeq(unaryExpr)) {
        // notUnknown(subResult);
        return new ResolveInfo(
            Optional.of(subResult.arity.get() + 1), unaryExpr.rebuild(subResult.exp));
      }
      return new ResolveInfo(ONE_ARITY, unaryExpr.rebuild(subResult.exp));
    }

    @Override
    public ResolveInfo visit(AlloyReflTransClosExpr unaryExpr) {
      // *X
      return arityTwoInAndOut(unaryExpr);
    }

    @Override
    public ResolveInfo visit(AlloyTransClosExpr unaryExpr) {
      // ^X
      return arityTwoInAndOut(unaryExpr);
    }

    @Override
    public ResolveInfo visit(AlloyTransExpr unaryExpr) {
      // ~X
      return arityTwoInAndOut(unaryExpr);
    }

    // expr.misc ------------------------

    @Override
    public ResolveInfo visit(AlloyBlock block) {
      List<AlloyExpr> newExprs = emptyList();
      if (block.exprs.size() == 1) {
        // if it is a block of size 1 then it could be a singleton set expr
        ResolveInfo oneR = this.visit(block.exprs.get(0));
        noArgArities(oneR);
        return new ResolveInfo(oneR.arity, new AlloyBlock(block.pos, List.of(oneR.exp)));
      } else {
        for (AlloyExpr e : block.exprs) {
          ResolveInfo r = this.visit(e);
          noArgArities(r);

          if (!r.arity.equals(ONE_ARITY)) { // !r.arity.equals(UNKNOWN_ARITY) && !) {
            throw AlloyModelError.mustBeFormula(e.pos, e.toString());
          }
          newExprs.add(r.exp);
        }
        return new ResolveInfo(ONE_ARITY, new AlloyBlock(block.pos, newExprs));
      }
    }

    @Override
    public ResolveInfo visit(AlloyBracketExpr bracketExpr) {

      // special case Int[..] or int[..] converts a number into an Alloy atom
      if (bracketExpr.expr instanceof AlloySigIntExpr || bracketExpr.expr instanceof AlloyIntExpr) {
        if (bracketExpr.exprs.size() != 1) {
          throw AlloyModelError.wrongNumberArgs(
              bracketExpr.pos, bracketExpr.toString(), 1, bracketExpr.exprs.size());
        } else {
          ResolveInfo intArgResolveInfo = this.visit(bracketExpr.exprs.get(0));
          if (!intArgResolveInfo.arity.equals(ONE_ARITY)) {
            throw AlloyModelError.arityMismatchPredFunCall(
                bracketExpr.pos,
                bracketExpr.expr.toString(),
                intArgResolveInfo.exp.toString(),
                1,
                intArgResolveInfo.arity.get());
          } else {
            return new ResolveInfo(
                ONE_ARITY, bracketExpr.rebuild(bracketExpr.expr, List.of(intArgResolveInfo.exp)));
          }
        }
      }
      // p[a,b,c]
      // (p[a])[b]
      ResolveInfo exprResult = visit(bracketExpr.expr);
      List<ResolveInfo> exprsResult = mapBy(bracketExpr.exprs, i -> this.visit(i));
      AlloyExpr resultExpr =
          new AlloyBracketExpr(bracketExpr.pos, exprResult.exp, mapBy(exprsResult, r -> r.exp));

      // notUnknown(exprResult);
      if (exprResult.argArities.isEmpty()) {
        // exprResult is not a pred/fun call that needs args so
        // this is just a regular join
        // interpreted as c.(b.(a.p))
        Optional<Integer> rightArity = exprResult.arity;
        for (ResolveInfo argR : exprsResult) {
          // notUnknown(argR);
          noArgArities(argR);
          Optional<Integer> leftArity = argR.arity;
          // if (leftArity.equals(UNKNOWN_ARITY)) {
          //    throw AlloyModelError.unknownArity(argR.exp.pos, argR.exp.toString());
          // } else {
          rightArity = Optional.of(leftArity.get() + rightArity.get() - 2);
          // }
        }
        return new ResolveInfo(rightArity, resultExpr);
      } else if (exprsResult.size() > exprResult.argArities.size()) {
        // too many args for the pred/fun
        // can be smaller  c.b.(p[a]) is okay
        throw AlloyModelError.wrongNumberArgs(
            bracketExpr.pos,
            bracketExpr.toString(),
            exprResult.argArities.size(),
            exprsResult.size());
      } else {
        // we know there are at least as many
        // args expected as the number provided
        // p[a,b,c]
        // (p[a])[b]
        // walk over expected argArities and exprsResults together
        Integer i = 0;
        // walk over arguments provided to compare
        // with what is expected
        for (ResolveInfo arg : exprsResult) {
          noArgArities(arg);
          // notUnknown(exprsResult.get(i));
          // not possible for argArity to be UNKNOWN
          if (arg.arity.equals(exprResult.argArities.get(i))) {
            i++;
          } else {
            throw AlloyModelError.arityMismatchPredFunCall(
                arg.exp.pos,
                bracketExpr.expr.toString(),
                arg.exp.toString(),
                exprResult.argArities.get(i).get(),
                arg.arity.get());
          }
        }
        if (i.equals(exprResult.argArities.size())) {
          // got all the needed args
          // KENG TODO: this might be the point to check against the expected returntype
          // of
          // the pred/fun
          return new ResolveInfo(exprResult.arity, resultExpr);
        } else {
          // still waiting for some args
          Optional<Integer> newArgArity = Optional.of(exprResult.arity.get() - i);
          return new ResolveInfo(
              // the ones still to match
              lastn(exprResult.argArities, exprResult.argArities.size() - i),
              exprResult.arity,
              resultExpr);
        }
      }
    }

    @Override
    public ResolveInfo visit(AlloyCphExpr comprehensionExpr) {
      // {x:X, y: Y} always means {x:one X, y: one Y}
      // no other multiplicities are allowed in a set comprehension Expr
      // each decl must be unary
      Integer declsArity = 0;
      List<AlloyDecl> newDecls = new ArrayList<AlloyDecl>();
      // these decls can never be an empty list
      for (AlloyDecl ds : comprehensionExpr.decls) {
        ResolveInfo dResult = this.visit(ds.expr);

        if (!dResult.arity.equals(ONE_ARITY)) {
          throw AlloyModelError.mustBeUnary(ds.pos, ds.toString());
        }
        if (ds.mul.isPresent() && !ds.mul.get().equals(AlloyQtEnum.ONE)) {
          throw AlloyModelError.mulOfDeclMustBeOne(ds.pos, ds.toString());
        }
        declsArity += ds.qnames.size();
        newDecls.add(ds.rebuild(AlloyQtEnum.ONE, dResult.exp));
        for (AlloyDecl d : ds.expand()) {
          localPush(nameSpaceQname(SMResolve.this.nameSpace, d.getName()), dResult.arity);
        }
      }

      AlloyExpr bodyExpr;
      if (comprehensionExpr.body.isPresent()) {

        ResolveInfo bodyResult = this.visit(comprehensionExpr.body.get());
        bodyExpr = bodyResult.exp;
        if (!bodyResult.arity.equals(ONE_ARITY)) // !bodyResult.arity.equals(UNKNOWN_ARITY) && )
        throw AlloyModelError.mustBeFormula(
              comprehensionExpr.pos,
              comprehensionExpr.body.toString() + " of arity " + bodyResult.arity.toString());

      } else {
        bodyExpr = null;
      }

      // take them off the stack
      for (AlloyDecl d : comprehensionExpr.decls) {
        for (AlloyDecl dd : d.expand()) localPop();
      }
      return new ResolveInfo(
          Optional.of(declsArity), new AlloyCphExpr(comprehensionExpr.pos, newDecls, bodyExpr));
    }

    @Override
    public ResolveInfo visit(AlloyDecl declExpr) {
      ResolveInfo typeResult = this.visit(declExpr.expr);
      Optional<Integer> typeArity = typeResult.arity;
      AlloyExpr newExpr = typeResult.exp;
      AlloyDecl newDecl = null;
      // notUnknown(typeResult);
      // x: <emptymul> "seq A" is allowed
      if (declExpr.mul.isEmpty() && !isSeq(newExpr)) {
        // setting default
        if (typeArity.equals(ONE_ARITY)) {
          // default: if arity of declExpr is ONE
          // then mul is ONE
          newDecl = declExpr.rebuild(AlloyQtEnum.ONE, newExpr);
        } else {
          // default: if arity of declExpr is ONE
          // then mul is SET
          newDecl = declExpr.rebuild(AlloyQtEnum.SET, newExpr);
        }
      } else {
        // mul has already been set or its newExpr is seq
        newDecl = declExpr.rebuild(newExpr);
      }
      if (isSeqDecl(declExpr) || isSeq(newExpr)) {
        // seq X is really Int -> X
        typeArity = Optional.of(typeArity.get() + 1);
      }
      // TODO: checking with Jack is mul of SEQ is empty?
      if (!newDecl.mul.isEmpty()) {
        // TODO: not sure what the purpose of this is?
        if (newDecl.mul.get().equals(AlloyQtEnum.ONE) && !typeArity.equals(ONE_ARITY)) {
          throw AlloyModelError.mustBeUnary(declExpr.pos, declExpr.toString());
        }
      }

      return new ResolveInfo(typeArity, newDecl);
    }

    @Override
    public ResolveInfo visit(AlloyIteExpr iteExpr) {

      ResolveInfo condResult = this.visit(iteExpr.cond);
      ResolveInfo conseqResult = this.visit(iteExpr.conseq);
      ResolveInfo altResult = this.visit(iteExpr.alt);
      if (!condResult.arity.equals(ONE_ARITY)) { // !condResult.arity.equals(UNKNOWN_ARITY) && ) {
        throw AlloyModelError.mustBeFormula(iteExpr.pos, condResult.exp.toString());
      }
      if (!conseqResult.arity.equals(
          altResult.arity)) { // !conseqResult.arity.equals(UNKNOWN_ARITY)
        // && !altResult.arity.equals(UNKNOWN_ARITY)
        // &&
        throw AlloyModelError.arityMismatch(
            iteExpr.pos, conseqResult.exp.toString(), altResult.exp.toString());
      }
      Optional<Integer> returnArity;
      // if (!conseqResult.arity.equals(UNKNOWN_ARITY)) returnArity = conseqResult.arity;
      // else
      // could be UNKNOWN_ARITY
      returnArity = conseqResult.arity;
      return new ResolveInfo(
          returnArity, iteExpr.rebuild(condResult.exp, conseqResult.exp, altResult.exp));
    }

    @Override
    public ResolveInfo visit(AlloyLetExpr letExpr) {

      List<AlloyLetExpr.AlloyLetAsn> newAsns = new ArrayList<AlloyLetExpr.AlloyLetAsn>();
      for (AlloyLetExpr.AlloyLetAsn l : letExpr.asns) {
        ResolveInfo lResult = this.visit(l.expr);
        // System.out.println(lResult.toString());
        newAsns.add(new AlloyLetExpr.AlloyLetAsn(l.pos, l.qname, lResult.exp));
        localPush(nameSpaceQname(SMResolve.this.nameSpace, l.getName()), lResult.arity);
        // System.out.println("local arities: " + localArities.toString());
      }
      ResolveInfo bodyResult = this.visit(letExpr.body);
      // take them off the stack
      for (AlloyLetExpr.AlloyLetAsn l : letExpr.asns) {
        localPop();
      }
      return new ResolveInfo(
          bodyResult.arity, new AlloyLetExpr(letExpr.pos, newAsns, bodyResult.exp));
    }

    @Override
    public ResolveInfo visit(AlloyQuantificationExpr quantificationExpr) {

      List<AlloyDecl> newDecls = new ArrayList<AlloyDecl>();
      for (AlloyDecl ds : quantificationExpr.decls) {
        // x,y:expr
        ResolveInfo dResult = this.visit(ds.expr);
        if (!dResult.arity.equals(ONE_ARITY)) { // !(dResult.arity.equals(UNKNOWN_ARITY) || )) {
          // higher order warning
          Reporter.INSTANCE.addWarning(
              new WarningUser(
                  ds.pos,
                  ONE_ARITY.toString()
                      + "Declaration is of arity "
                      + dResult.arity.toString()
                      + ", which is greater than 1: "
                      + ds.toString()));
        }
        // Make the binding multiplicity explicit and retain the annotated bound.
        AlloyDecl resolvedDecl = ds.rebuild(dResult.exp);
        if (ds.mul.isEmpty() && !isSeq(dResult.exp)) {
          AlloyQtEnum defaultMul =
              dResult.arity.equals(ONE_ARITY) ? AlloyQtEnum.ONE : AlloyQtEnum.SET;
          resolvedDecl = ds.rebuild(defaultMul, dResult.exp);
        }
        newDecls.add(resolvedDecl);
        for (AlloyDecl d : ds.expand()) {
          localPush(nameSpaceQname(SMResolve.this.nameSpace, d.getName()), dResult.arity);
        }
      }

      ResolveInfo bodyResult = this.visit(quantificationExpr.body);
      if (!bodyResult.arity.equals(ONE_ARITY)) // !bodyResult.arity.equals(UNKNOWN_ARITY) && )
      throw AlloyModelError.mustBeFormula(
            quantificationExpr.pos, quantificationExpr.body.toString());

      // take them off the stack
      for (AlloyDecl ds : quantificationExpr.decls) {
        for (AlloyDecl d : ds.expand()) {
          localPop();
        }
      }
      return new ResolveInfo(
          ONE_ARITY,
          new AlloyQuantificationExpr(
              quantificationExpr.pos, quantificationExpr.quant, newDecls, bodyResult.exp));
    }

    @Override
    public ResolveInfo visit(AlloyParenExpr parenExpr) {
      ResolveInfo subResult = visit(parenExpr.sub);
      return new ResolveInfo(
          subResult.argArities, subResult.arity, new AlloyParenExpr(parenExpr.pos, subResult.exp));
    }

    // expr.var ----------------------------

    @Override
    public ResolveInfo visit(AlloyVarExpr varExpr) {
      if (varExpr instanceof AlloyQnameExpr) {

        // local lookup takes precedence
        Optional<Integer> x = localLookup(unknownQname(varExpr.getName()));
        if (x.isPresent()) return new ResolveInfo(x, varExpr);

        if (((AlloyQnameExpr) varExpr).kind == Kind.FIELD) {
          // already fully resolved
          // varExpr has the qname of the form "nameSpace/sigParentName/fieldName"
          // as in "this/A/f"
          // must exist
          // make it [this,A,f] so we can lookup its arity
          Qname qname = alloyQnameExprToQname((AlloyQnameExpr) varExpr);
          return new ResolveInfo(SMResolve.this.fieldArity(qname), varExpr);
        }
        // this qname may have UNKNOWN_NAMESPACE in it and should only be used for lookups
        Qname qname = unknownQname(varExpr.getName());
        // KENG TODO: sigs don't have priority over fields in disambiguation so order of ite
        // needs fixing
        // System.out.println("looking up2: " + varExpr.toString());

        List<Qname> sigMatches = SMResolve.this.sigQnameMatches(qname, this.nameSpaceWithin);
        List<Qname> fieldMatches = SMResolve.this.fieldQnameMatches(qname, this.nameSpaceWithin);
        List<Qname> predFunMatches =
            SMResolve.this.predFunQnameMatches(qname, this.nameSpaceWithin);

        // KENG: in order to ensure that incorrect resolutions are not chosen
        // throw an error now if it is overloaded between all three of sigs/fields/predFuns
        if (sigMatches.size() + fieldMatches.size() + predFunMatches.size() > 1) {
          System.out.println("sigs options: " + sigMatches.toString());
          System.out.println("field options: " + fieldMatches.toString());
          System.out.println("predFuns options: " + predFunMatches.toString());
          throw AlloyModelError.cannotResolveOverloadedName(varExpr.pos, varExpr.toString());
        }
        // after this max one of the cases below will work

        Qname chosen;
        if (SMResolve.this.isSig(qname, this.nameSpaceWithin)) {
          // System.out.println("looking up3: " + varExpr.toString());
          // KENG NOTE: I'm picking one for now

          chosen = SMResolve.this.sigQnameMatches(qname, this.nameSpaceWithin).get(0);
          // KENG TODO may be multiple matches in different namespaces
          // for now I'm just saying the arity is 1
          return new ResolveInfo(Optional.of(1), chosen.toAlloyExpr(varExpr.pos, Kind.SIG));

        } else if (SMResolve.this.isField(qname, this.nameSpaceWithin)) {
          // KENG NOTE: I'm picking one for now
          chosen = SMResolve.this.fieldQnameMatches(qname, this.nameSpaceWithin).get(0);

          if (SMResolve.this.sigParentOfField.isPresent()) {
            // we are checking a bounding expression of a field
            // any field used must be within this sig
            // it is allowed but the arity is not -1 the arity returned from the
            // fieldTable
            // the isFieldResolved makes us disallow use before declare of fields in the
            // same sig
            if (!SMResolve.this.isFieldResolved(chosen)) {
              throw AlloyModelError.unknownName(varExpr.pos, varExpr.toString());
            } else if (SMResolve.this.sigParentOfField.get().equals(chosen.sigParent)) {
              throw AlloyModelError.cannotRefFieldInBoundingExprOutsideOfItsSig(
                  varExpr.getName(), SMResolve.this.sigParentOfField.get().fullName());
            } else {
              // if symbol has same parent sig as the field we are checking
              // implicitly the sigParent is already dot joined to the fieldName so we
              // subtract 1
              return new ResolveInfo(
                  SMResolve.this.fieldArity(chosen).map(b -> b - 1),
                  chosen.toAlloyExpr(varExpr.pos, Kind.FIELD));
            }
          } else {
            // System.out.println("looking up5: " + varExpr.toString());
            // sigParent is absent meaning we are not checking a bounding
            // expression of a field
            // KENG NOTE: I'm picking one for now
            chosen = SMResolve.this.fieldQnameMatches(qname, this.nameSpaceWithin).get(0);
            return new ResolveInfo(
                SMResolve.this.fieldArity(chosen), chosen.toAlloyExpr(varExpr.pos, Kind.FIELD));
          }
        } else if (SMResolve.this.usePredFun && (SMResolve.this.isPredFun(qname))) {
          // System.out.println("looking up6: " + varExpr.toString());
          // KENG NOTE: I'm picking one for now
          chosen = SMResolve.this.predFunQnameMatches(qname, this.nameSpaceWithin).get(0);
          Optional<Integer> returnArity = SMResolve.this.predFunReturnArity(chosen);
          if (returnArity.isPresent()) {
            List<Optional<Integer>> argsArities = SMResolve.this.predFunArgArities(chosen);
            return new ResolveInfo(
                argsArities, returnArity, chosen.toAlloyExpr(varExpr.pos, Kind.PREDFUN));
          } else {
            throw AlloyModelError.unknownName(varExpr.pos, varExpr.toString());
          }
        } else {
          throw AlloyModelError.unknownName(varExpr.pos, varExpr.toString());
        }
      } else {
        // other AlloyVarExpr types
        return switch (varExpr) {
          case AlloyIdenExpr ignored -> new ResolveInfo(TWO_ARITY, varExpr);
          case AlloyUnivExpr ignored -> new ResolveInfo(ONE_ARITY, varExpr);
          case AlloyNoneExpr ignored -> new ResolveInfo(ONE_ARITY, varExpr);

          // builtins that are used in util/integer
          case AlloyFunMaxExpr ignored -> new ResolveInfo(ONE_ARITY, varExpr);
          case AlloyFunMinExpr ignored -> new ResolveInfo(ONE_ARITY, varExpr);

          case AlloyFunNextExpr q -> new ResolveInfo(TWO_ARITY, varExpr);
          case AlloyAtNameExpr q ->
              throw AssumptionError.atNotAllowed(varExpr.pos, varExpr.toString());
          case AlloyThisExpr q ->
              throw AssumptionError.thisNotAllowed(varExpr.pos, varExpr.toString());
          case AlloyPredTotOrdExpr q ->
              new ResolveInfo(List.of(ONE_ARITY, ONE_ARITY, TWO_ARITY), ONE_ARITY, varExpr);
          case AlloyNumExpr q -> new ResolveInfo(ONE_ARITY, varExpr);
          case AlloyIntExpr q -> new ResolveInfo(ONE_ARITY, varExpr);
          case AlloySigIntExpr q -> new ResolveInfo(ONE_ARITY, varExpr);
          case AlloyStringExpr q -> new ResolveInfo(ONE_ARITY, varExpr);
          // used a sig Int
          case AlloyStrLiteralExpr q -> new ResolveInfo(ONE_ARITY, varExpr);
          // TODO: fix this! it does not cover enough cases
          default -> {
            System.out.println(varExpr.toString() + " of class " + varExpr.getClass().getName());
            throw AlloyModelImplError.shouldNotReach();
          }
        };
      }
    }
  }
}
