package app.statedb.app.journal;

import static org.junit.jupiter.api.Assertions.assertThrows;

import app.statedb.persistence.journal.JournalEntryView;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class JournalEntryViewTest {
  private static final ObjectMapper MAPPER = new ObjectMapper();

  @ParameterizedTest
  @ValueSource(strings = {"1.5", "1.0", "1e20", "18446744073709551617", "\"1\"", "true"})
  void sequenceIdRequiresAnExactLong(String value) throws Exception {
    var entry = new JournalEntryView(MAPPER.readTree("{\"sequenceID\":" + value + "}"));
    assertThrows(IllegalArgumentException.class, entry::sequenceId);
  }

  @Test
  void promotedNumbersRejectLossyConversions() throws Exception {
    var entry =
        new JournalEntryView(
            MAPPER.readTree(
                """
                {"kind":65536,"operationID":1.5,"version":1.5,"removeOld":"0"}
                """));
    assertThrows(IllegalArgumentException.class, entry::kind);
    assertThrows(IllegalArgumentException.class, entry::operationId);
    assertThrows(IllegalArgumentException.class, entry::version);
    assertThrows(IllegalArgumentException.class, entry::removeOld);
  }
}
