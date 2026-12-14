# Technical debt affecting evaluation

## False recursion errors when a local variable shares a callable name

**Status:** Open. This fails during semantic model resolution, before instance
evaluation starts. It is independent of integer overflow and multiplicity checks.

**What happens:** A valid model can raise `AlloyModelError: recursive pred/fun defn`
even though its predicates and functions do not actually call each other in a cycle.
A local variable sharing a predicate/function name is enough to trigger the problem.

**Compact reproducer:** Parse this complete model into `AlloyModel`, then call
`model.resolve()` once. No instance, command, second resolve, or generated helper is needed.

```alloy
pred p { let x = 0 | some x }
fun x: Int { p => 0 else 1 }
```

Expected: resolution succeeds. The `x` inside `p` is the local integer `0`.
Only the function `x` calls `p`.

Actual: our resolver reports `recursive pred/fun defn: [this, p]`.
Native Alloy accepts the same model (checked with
`CompUtil.parseEverything_fromString(A4Reporter.NOP, source)`). For our parser,
use `AlloyParser.alloyParseFromCharStream(CharStreams.fromString(source),
"shadowing.als")` and pass its result to the `AlloyModel` constructor.

**Why:** Before resolving callable bodies, the model scans them to decide which
callables must be resolved first. In
[`SMPredFuns.java`](../alloymodel/SMPredFuns.java), `collectUsedPredFuns` treats every
`AlloyQnameExpr` whose spelling matches a callable as a dependency. It does not track
local bindings or honor the name's already-resolved symbol kind.

In the example, the scan invents `p → x` from the local `x`. The real call gives
`x → p`. `getDepsVis` feeds these dependencies to `resolvePredFunData`, whose cycle
check then rejects the invented cycle. This dependency scan runs before body name
resolution, so improving that later resolution alone does not remove this failure.

**Context:** Generated multiplicity helpers once triggered the same problem with
source-like names such as `sm_image_0`. Their current `<sm:image:0>` /
`<sm:preimage:0>` spellings cannot be written as source identifiers, which prevents
that particular collision. It does not fix ordinary local-variable shadowing.
`EvaluatorBinaryArrowMultiplicityTest.helperLikeCallablesCanReferBackBeforeOrAfterInitialResolution`
covers the generated-name mitigation, not a fix for this reproducer.

Name-resolution/overloading work is being handled separately; coordinate this issue
with that work. Other previously reported recursion errors on satisfiable models
have not been traced to this cause and should be investigated independently.

## Sequence bounds as arrow operands

**Status:** Deferred, minor issue. Sequence semantics are separate follow-up work,
outside the multiplicity-resolution roadmap and its completion criteria.

**What happens:** Native Alloy accepts parenthesized sequence bounds on either
side of an arrow, but our resolver explicitly rejects them. This affects field
and callable declarations as well as subset bounds, even without arrow multiplicities.

**Compact reproducer:** Parse this complete model into `AlloyModel` using the
parser API described above, then call `model.resolve()` once:

```alloy
sig A { f: A -> (seq A) }
```

Expected: resolution accepts this native-valid bound and preserves its sequence
meaning. Actual: `AlloyModelError` reports that `seq operands are not supported`.
The mirrored `(seq A) -> A` is also native-valid, as is the subset bound
`r in A -> one (seq A)`. Native Alloy requires parentheses here; the spelling
`A -> seq A` is rejected.

**Why:** In [`SMResolve.java`](../alloymodel/SMResolve.java),
`visit(AlloyArrowExpr)` rejects direct `AlloyQtExpr` operands after looking through
parentheses. That node class includes both Boolean cardinality expressions such
as `one A` and the relational sequence bound `seq A`. The resolver already gives
`seq A` an extra index column in `visit(AlloyQtExpr)`, but does not establish the
sequence constraints needed for these arrow bounds. Allowing the node through
alone would leave those constraints unenforced.

**Semantic context:** `A -> (seq B)` gives each `A` its own sequence of `B` values,
represented by `A → index → B` tuples. `(seq A) -> B` gives each `B` a sequence
of `A` values, represented by `index → A → B` tuples. Each slice must satisfy
sequence rules independently: used indices start at zero without gaps, with exactly
one value at each used index. Empty sequences and repeated values are allowed.
The precise index domain and length limits depend on Alloy's sequence scope and
integer semantics and need verification when this is addressed.

The prefix/suffix slices in [`ArrowMultiplicity.java`](../alloymodel/ArrowMultiplicity.java)
may be reusable, but the sequence-specific conditions are additional semantics.
Useful future comparisons with native Alloy include both arrow directions, empty
and valid sequences, missing zero/gaps, multiple values at one index, repeated
values, index limits and different sequences for different outer values. UNKNOWN
and overflow behavior need their own policy; concrete native agreement alone is
insufficient.

`ArrowOperandResolutionTest.nativeAlloyAllowsParenthesizedSeqOperandsWhichRemainExplicitlyUnsupportedHere`
currently checks native acceptance and our explicit rejection. Keep that boundary
until sequence semantics are implemented; later support must also survive rebuilding,
repeated resolution, copying and the relevant declaration/field/callable paths.

## Signature lookup fails when a module is opened directly and transitively

**Status:** Open. Resolution fails while processing the imported fact, before
instance evaluation.

**Reproducer:** Put these three files in the same directory, parse `main.als`
with `AlloyParser.alloyParse(path)`, construct an `AlloyModel`, and call
`model.resolve()`.

`main.als`

```alloy
open types
open child
```

`child.als`

```alloy
open types
fact { some A }
```

`types.als`

```alloy
sig A {}
```

Expected: resolution succeeds and `A` in the fact refers to the signature
provided by `child.als`'s `open types`. The bundled Alloy Analyzer accepts these
files and reports one user signature, `types/A`.

Actual: Dash+ registers both `[types, A]` and `[child/types, A]`. Resolving
`some A` raises `AlloyModelError: Sig not recognized within imported file: [?, A]`.
The `?` is the namespace marker for the unqualified reference.

**Source:** [`SMImports.createImport`](../alloymodel/SMImports.java) registers
imports under parent-qualified namespaces, so the two opens of the same module
create separate entries. When [`SMResolve.ResolveVis`](../alloymodel/SMResolve.java)
resolves the fact's unqualified `A` in namespace `child`,
[`SMSigs.sigQnameMatches`](../alloymodel/SMSigs.java) finds both signatures by
name. With multiple candidates in an imported module, it requires a candidate
whose namespace exactly equals `child`. Neither candidate does, so it throws.
The lookup does not consult the imports visible from `child` to find the
signature introduced by its own `open types`.

## Implicit receiver in signature-prefixed predicates

**Status:** Open. This is a gap in semantic model support for receiver
declarations. The parser accepts the syntax, and resolution fails before
instance evaluation.

**Reproducer:** Resolve `testing-models/view-backing.als`. The bundled Alloy
Analyzer accepts the file. Dash+ raises
`AssumptionError: 'this' not allowed here: this` at line 118, column 40,
on the `this` in `pre.obj[this]` inside `pred MapRef.keySet`.

This smaller model produces the same error in Dash+ and is accepted by
the bundled Analyzer.

```alloy
sig A {}
pred A.p { some this }
run { some a: A | a.p }
```

In the small model, replacing `pred A.p { some this }` with
`pred p[self: A] { some self }` lets Dash+ resolve the model with the same
`a.p` call.

**Source:** [`AlloyParaParseVis`](../alloyast/paragraph/AlloyParaParseVis.java)
preserves the signature prefix in `sigRef`.
[`AMThisPredParas.addSMPara`](../alloymodel/AMThisPredParas.java) passes only
the explicit arguments to the semantic model, leaving the implicit first
parameter unbound. When [`SMPredFuns`](../alloymodel/SMPredFuns.java) resolves
the body, [`SMResolve.ResolveVis`](../alloymodel/SMResolve.java) rejects the
standalone `AlloyThisExpr`. [`AMThisFunParas`](../alloymodel/AMThisFunParas.java)
also omits the signature prefix when registering functions.

## Local import aliases fail inside imported modules

**Status:** Open. This is a qualified-name resolution bug reached by the
Zigbee `node.als` model once its companion files are available.

**Reproducer:** Put `open util/natural` in a file and resolve it. The bundled
Analyzer accepts it. Dash+ raises `AlloyModelError: unknown name: ord/next`
at `models/util/natural.als`, line 37, column 38, in `ord/next[n]` in the
body of `inc`. The full Zigbee model hits the same error through
`node → neighbor → types → util/natural`.

**Source:** `util/natural` opens `util/ordering[Natural]` as `ord`.
[`SMImports.createImport`](../alloymodel/SMImports.java) registers that
alias under the parent namespace, so `next` is stored under `natural/ord`
in the small reproducer and under `neighbor/types/natural/ord` in the full
model. [`SMResolve.ResolveVis`](../alloymodel/SMResolve.java) converts
`ord/next` with [`Qname.unknownQname`](../alloymodel/Qname.java), yielding
namespace `ord`. [`SMPredFuns.predFunQnameMatches`](../alloymodel/SMPredFuns.java)
filters by that exact namespace without resolving `ord` relative to the
module containing the call.

## Signature hierarchy constraints during instance evaluation

**Open.** The semantic model now checks `one`, `lone`, and `some`, including
the implicit `one` on each enum value. It still lacks explicit constraints
for parent membership, disjointness of sibling extensions, and coverage of
abstract signatures that have extensions.

For example, evaluate this model against XML where each value has one
distinct atom and `Color` has an extra direct atom.

```alloy
enum Color { Red, Green, Blue }
```

[Instance.getAllSigValues](../alloyinterface/Instance.java) collects atoms
from the XML extension hierarchy. All three singleton checks can pass even
though `Color = Red + Green + Blue` is false.

Add general hierarchy constraints to the semantic model so enums and
ordinary signatures share the checks. Test that the evaluator rejects the
extra atom, overlapping sibling extensions, and a subset atom outside its
declared parent union. Overlapping `in` subsets should remain valid.

## Implicit enum ordering

**Open.** [AMThisEnumParas](../alloymodel/AMThisEnumParas.java) records
the enum parent's exact scope and marks it as ordered in
[SMCmds](../alloymodel/SMCmds.java). Enum registration does not introduce
the implicit ordering functions or constrain the order of the values.

```alloy
enum Color { Red, Green, Blue }
fact { first = Red and next[Red] = Green and next[Green] = Blue and last = Blue }
```

Implement [Alloy's implicit enum ordering](https://alloy.readthedocs.io/en/latest/language/signatures.html#enums)
using the existing ordering support. A total order alone permits permutations.
Verify that the example resolves and evaluates to `TRUE` on an Analyzer
instance, that a different order is rejected, and that unqualified `first`
is ambiguous when two enums are in scope.
