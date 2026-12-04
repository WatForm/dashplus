package ca.uwaterloo.watform.alloymodel;

import static ca.uwaterloo.watform.parser.AlloyParser.alloyParseFromCharStream;
import static org.junit.jupiter.api.Assertions.*;

import edu.mit.csail.sdg.alloy4.A4Reporter;
import edu.mit.csail.sdg.parser.CompUtil;
import java.util.List;
import org.antlr.v4.runtime.CharStreams;
import org.junit.jupiter.api.Test;

class ArrowOperandResolutionTest {
  private static AlloyModel model(String source) {
    return new AlloyModel(
        alloyParseFromCharStream(CharStreams.fromString(source), "arrow-operands.als"));
  }

  @Test
  void unannotatedArrowsRejectZeroAndNegativeArityAndDirectUnaryWrappers() {
    for (String expression :
        List.of(
            "(0 . 1) -> 2", "0 -> (1 . 2)",
            "((0 . 1) . 2) -> 3", "0 -> ((1 . 2) . 3)",
            "(one 0) -> 1", "0 -> (some 1)",
            "(lone 0) -> 1", "0 -> (no 1)",
            "0 -> ((one 1) -> 2)", "(0 -> (1 . 2)) -> 3")) {
      AlloyModel model = model("fact { (" + expression + ") = (" + expression + ") }");
      var error = assertThrows(AlloyModelError.class, model::resolve, expression);
      assertTrue(error.getMessage().contains("positive arity"), error.getMessage());
    }
  }

  @Test
  void ordinaryTupleProductsStillResolveThroughNestedParentheses() {
    AlloyModel model = model("fact { ((0 -> 1) -> (2 -> 3)) = (0 -> 1 -> 2 -> 3) }");
    String source = model.toString();
    assertDoesNotThrow(model::resolve);
    String resolved = model.allConstraints().getFirst().toString();
    assertDoesNotThrow(model::resolve);
    assertEquals(resolved, model.allConstraints().getFirst().toString());
    assertEquals(source, model.toString());
  }

  @Test
  void nativeAlloyAllowsParenthesizedSeqOperandsWhichRemainExplicitlyUnsupportedHere() {
    for (String source :
        List.of(
            "sig A { f: A -> (seq A) }",
            "sig A { f: (seq A) -> A }",
            "sig A {} pred p[r: A -> (seq A)] {}",
            "sig A {} pred p[r: (seq A) -> A] {}",
            "sig A {} fact { (none -> none -> none) in A -> (seq A) }",
            "sig A {} fact { (none -> none -> none) in (seq A) -> A }",
            "sig A {} fact { (none -> none -> none) in A -> one (seq A) }")) {
      assertDoesNotThrow(() -> CompUtil.parseEverything_fromString(A4Reporter.NOP, source), source);
      AlloyModel model = model(source);
      var error = assertThrows(AlloyModelError.class, model::resolve, source);
      assertTrue(error.getMessage().contains("seq operands are not supported"), error.getMessage());
    }
  }
}
