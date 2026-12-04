package ca.uwaterloo.watform.alloymodel;

import static ca.uwaterloo.watform.dashast.DashParser.dashParseToModel;
import static org.junit.jupiter.api.Assertions.*;

import ca.uwaterloo.watform.dashtoalloy.DashToAlloy;
import org.junit.jupiter.api.Test;

class ResolvedDashTranslationTest {
  @Test
  void translatorCanExtendTheCopyOfAResolvedDashModel() {
    var dash = dashParseToModel("src/test/resources/dashmodel/minimal.dsh");
    dash.resolve();
    String original = dash.toString();
    AlloyModel translated = new DashToAlloy(dash).translate();
    assertTrue(translated.allSigQnames().size() > dash.allSigQnames().size());
    assertEquals(original, dash.toString());
    assertDoesNotThrow(translated::resolve);
  }
}
