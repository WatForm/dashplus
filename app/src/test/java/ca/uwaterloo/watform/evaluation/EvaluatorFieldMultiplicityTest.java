package ca.uwaterloo.watform.evaluation;

import static ca.uwaterloo.watform.evaluation.EvaluatorBinaryArrowMultiplicityTest.model;
import static ca.uwaterloo.watform.evaluation.ThreeVal.*;
import static org.junit.jupiter.api.Assertions.*;

import ca.uwaterloo.watform.alloyinterface.Instance;
import ca.uwaterloo.watform.alloymodel.AlloyModel;
import ca.uwaterloo.watform.alloymodel.AlloyModelError;
import java.util.List;
import java.util.OptionalInt;
import org.junit.jupiter.api.Test;

class EvaluatorFieldMultiplicityTest {
  private static String atoms(String... labels) {
    var xml = new StringBuilder();
    for (String label : labels) xml.append("<atom label=\"").append(label).append("\"/>");
    return xml.toString();
  }

  private static String tuple(String... labels) {
    return "<tuple>" + atoms(labels) + "</tuple>";
  }

  private static String field(String name, int id, int parent, String tuples) {
    return "<field label=\"%s\" ID=\"%d\" parentID=\"%d\">%s</field>".formatted(name, id, parent, tuples);
  }

  private static Instance instance(String owners, String fields) {
    return new Instance("""
        <alloy><instance bitwidth="4" maxseq="4">
        <sig label="univ" ID="0" builtin="yes"/>
        <sig label="this/A" ID="2" parentID="0">%s</sig>
        %s%s</instance></alloy>
        """.formatted(atoms("A$0", "A$1"), owners, fields));
  }

  private static Instance withField(String owners, String tuples) {
    return instance("<sig label=\"this/S\" ID=\"1\" parentID=\"0\">" + owners + "</sig>",
        field("f", 3, 1, tuples));
  }

  private static ThreeVal evaluate(AlloyModel model, Instance instance) {
    return EvaluationCli.evaluateConstraints(model, instance, OptionalInt.empty(), false);
  }

  @Test
  void unaryBoundsApplyIndependentlyToEachOwnerAndEachInstance() {
    var owners = atoms("S$0", "S$1");
    var empty = withField(owners, "");
    var valid = withField(owners, tuple("S$0", "A$0") + tuple("S$1", "A$1"));
    var uneven = withField(owners, tuple("S$0", "A$0") + tuple("S$0", "A$1"));
    var multiple = withField(owners, tuple("S$0", "A$0") + tuple("S$0", "A$1") + tuple("S$1", "A$1"));
    for (String mul : List.of("", "one", "lone", "some", "set")) {
      var model = model("sig A {} sig S { f: " + mul + " A }");
      String source = model.toString();
      model.resolve();
      assertEquals(1, model.allConstraints().size());
      assertEquals(TRUE, evaluate(model, valid), mul);
      assertEquals(mul.equals("set") || mul.equals("lone") ? TRUE : FALSE, evaluate(model, empty), mul);
      assertEquals(mul.equals("set") ? TRUE : FALSE, evaluate(model, uneven), mul);
      assertEquals(mul.equals("set") || mul.equals("some") ? TRUE : FALSE, evaluate(model, multiple), mul);
      assertEquals(TRUE, evaluate(model, withField("", "")), mul);
      assertEquals(TRUE, evaluate(model, valid), mul);
      assertEquals(source, model.toString());
    }
  }

  @Test
  void higherArityBoundsSeparateWholeFieldCardinalityFromArrowSlices() {
    String owners = atoms("S$0", "S$1");
    String first = tuple("S$0", "A$0", "A$0") + tuple("S$0", "A$1", "A$0");
    String second = tuple("S$1", "A$0", "A$1") + tuple("S$1", "A$1", "A$1");
    var plain = model("sig A {} sig S { f: A -> A }");
    plain.resolve();
    assertEquals(TRUE, evaluate(plain, withField(owners, "")));
    assertEquals(TRUE, evaluate(plain, withField(owners, first + second)));
    var arrows = model("sig A {} sig S { f: A -> one A }");
    arrows.resolve();
    assertEquals(TRUE, evaluate(arrows, withField(owners, first + second)));
    assertEquals(FALSE, evaluate(arrows, withField(owners, first)));
    assertEquals(FALSE, evaluate(arrows, withField(owners, first + second + tuple("S$0", "A$0", "A$1"))));
    var exactOne = model("sig A {} sig S { f: one (A -> A) }");
    exactOne.resolve();
    assertEquals(FALSE, evaluate(exactOne, withField(owners, first + second)));
    assertEquals(TRUE, evaluate(exactOne, withField(owners, tuple("S$0", "A$0", "A$0") + tuple("S$1", "A$1", "A$1"))));
  }

  @Test
  void definedFieldRequiresTheFullBoundPerOwner() {
    var model = model("sig A {} sig S { f = A }");
    model.resolve();
    var owners = atoms("S$0");
    assertEquals(TRUE, evaluate(model, withField(owners, tuple("S$0", "A$0") + tuple("S$0", "A$1"))));
    assertEquals(FALSE, evaluate(model, withField(owners, tuple("S$0", "A$0"))));
  }

  @Test
  void retryAfterAFailedSignatureFactCreatesEachFieldCheckOnce() {
    var model = model("sig A {} sig S { f: one A } { some Missing }");
    assertThrows(AlloyModelError.class, model::resolve);
    model.addSig("Missing");
    model.resolve();
    model.resolve();
    assertEquals(2, model.allConstraints().size());
  }

  @Test
  void copiedPendingChecksDrainOnceAndLateFieldsUseTheirInheritedOwnerBounds() {
    var original = model("sig A {} sig S { allowed: set A }");
    var copy = original.copy();
    copy.resolve();
    assertEquals(0, original.allConstraints().size());
    original.resolve();
    var child = model("sig Child extends S { f, g: allowed }");
    child.allSigParas().forEach(copy::addPara);
    String owners = "<sig label=\"this/S\" ID=\"1\" parentID=\"0\"/>"
        + "<sig label=\"this/Child\" ID=\"3\" parentID=\"1\">" + atoms("C$0", "C$1") + "</sig>";
    String matching = tuple("C$0", "A$0") + tuple("C$1", "A$1");
    String base = field("allowed", 4, 1, matching) + field("f", 5, 3, matching);
    var valid = instance(owners, base + field("g", 6, 3, matching));
    var swapped = instance(owners, base + field("g", 6, 3, tuple("C$0", "A$1") + tuple("C$1", "A$0")));
    for (int pass = 0; pass < 2; pass++) {
      copy.resolve();
      assertEquals(3, copy.allConstraints().size());
      assertEquals(TRUE, evaluate(copy, valid));
      assertEquals(FALSE, evaluate(copy, swapped));
      assertEquals(FALSE, evaluate(copy, instance(owners, base + field("g", 6, 3, ""))));
    }
    copy.addFact("arity", model("fact { f in Child -> A }").allFactParas().getFirst().block.exprs);
    copy.resolve();
    assertEquals(4, copy.allConstraints().size());
    assertEquals(TRUE, evaluate(copy, valid));
    assertEquals(1, original.allConstraints().size());
  }
}
