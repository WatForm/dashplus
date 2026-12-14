package ca.uwaterloo.watform.evaluation;

import static ca.uwaterloo.watform.evaluation.EvaluatorBinaryArrowMultiplicityTest.model;
import static ca.uwaterloo.watform.evaluation.ThreeVal.*;
import static ca.uwaterloo.watform.parser.AlloyParser.alloyParse;
import static org.junit.jupiter.api.Assertions.assertEquals;

import ca.uwaterloo.watform.alloyinterface.Instance;
import ca.uwaterloo.watform.alloymodel.AlloyModel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.OptionalInt;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class EvaluatorSignatureMultiplicityTest {
  private static String sig(String name, int id, int parent, String... atoms) {
    var xml = new StringBuilder(
        "<sig label=\"%s\" ID=\"%d\" parentID=\"%d\">".formatted(name, id, parent));
    for (String atom : atoms) xml.append("<atom label=\"").append(atom).append("\"/>");
    return xml.append("</sig>").toString();
  }

  private static ThreeVal evaluate(AlloyModel model, String signatures) {
    var instance = new Instance("""
        <alloy><instance bitwidth="4" maxseq="4">
        <sig label="univ" ID="0" builtin="yes"/>
        %s</instance></alloy>
        """.formatted(signatures));
    return EvaluationCli.evaluateConstraints(model, instance, OptionalInt.empty(), false);
  }

  @Test
  void multiplicityChecksTheWholeSignatureIncludingTheEmptySet() {
    for (String mul : List.of("one", "lone", "some", "")) {
      var model = model(mul + " sig A {}");
      String source = model.toString();
      model.resolve();
      assertEquals(mul.isEmpty() ? 0 : 1, model.allConstraints().size());
      assertEquals(mul.isEmpty() || mul.equals("lone") ? TRUE : FALSE,
          evaluate(model, sig("this/A", 1, 0)), mul);
      assertEquals(TRUE, evaluate(model, sig("this/A", 1, 0, "A$0")), mul);
      assertEquals(mul.isEmpty() || mul.equals("some") ? TRUE : FALSE,
          evaluate(model, sig("this/A", 1, 0, "A$0", "A$1")), mul);
      assertEquals(source, model.toString());
    }
  }

  @Test
  void groupedSignaturesAndEnumValuesAreCheckedIndependently() {
    for (String source : List.of("one sig Red, Blue {}", "enum Color { Red, Blue }")) {
      var model = model(source);
      model.resolve();
      int parent = source.startsWith("enum") ? 1 : 0;
      String color = parent == 1 ? sig("this/Color", 1, 0) : "";
      String red = sig("this/Red", 2, parent, "Red$0");
      String blue = sig("this/Blue", 3, parent, "Blue$0");
      assertEquals(2, model.allConstraints().size());
      assertEquals(TRUE, evaluate(model, color + red + blue));
      assertEquals(FALSE, evaluate(model, color + sig("this/Red", 2, parent) + blue));
      assertEquals(FALSE, evaluate(model, color + red + sig("this/Blue", 3, parent, "Blue$0", "Blue$1")));
    }
  }

  @Test
  void singletonIncludesAtomsOfExtendingSignatures() {
    var model = model("one sig A {} sig B extends A {}");
    model.resolve();
    String child = sig("this/B", 2, 1, "B$0");
    assertEquals(TRUE, evaluate(model, sig("this/A", 1, 0) + child));
    assertEquals(FALSE, evaluate(model, sig("this/A", 1, 0, "A$0") + child));
  }

  @Test
  void subsetMultiplicityUsesOnlyTheSubset() {
    var model = model("sig A {} one sig B in A {}");
    model.resolve();
    String parent = sig("this/A", 1, 0, "A$0", "A$1");
    assertEquals(TRUE, evaluate(model, parent + sig("this/B", 2, 0, "A$0")));
    assertEquals(FALSE, evaluate(model, parent + sig("this/B", 2, 0)));
  }

  @Test
  void importedMultiplicityUsesTheImportNamespace(@TempDir Path dir) throws Exception {
    Files.writeString(dir.resolve("helper.als"), "module helper\none sig A {}");
    Path main = Files.writeString(dir.resolve("main.als"), "open helper as h\nsig A {}");
    var model = new AlloyModel(alloyParse(main.toString()));
    model.resolve();
    String local = sig("this/A", 1, 0);
    assertEquals(TRUE, evaluate(model, local + sig("h/A", 2, 0, "A$0")));
    assertEquals(FALSE, evaluate(model, local + sig("h/A", 2, 0)));
  }
}
