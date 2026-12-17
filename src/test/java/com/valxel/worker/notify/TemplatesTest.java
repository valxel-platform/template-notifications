package com.valxel.worker.notify;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.valxel.worker.events.InvalidEventException;
import java.util.Map;
import org.junit.jupiter.api.Test;

class TemplatesTest {

    private final Templates templates = new Templates();

    @Test
    void fillsTheSubjectAndBody() {
        Templates.Message m = templates.render("welcome", Map.of("name", "Ada"));
        assertThat(m.subject()).isEqualTo("Welcome, Ada");
        assertThat(m.body()).startsWith("Hello Ada,\n");
    }

    @Test
    void aValueCantAddAHeader() {
        assertThat(templates.render("welcome", Map.of("name", "Ada\r\nBcc: x@example.com")).subject())
                .isEqualTo("Welcome, Ada Bcc: x@example.com");
    }

    @Test
    void aMissingValueNamesTheFieldNotAValue() {
        assertThatThrownBy(() -> templates.render("welcome", Map.of()))
                .isInstanceOf(InvalidEventException.class).hasMessage("template welcome needs values.name");
    }

    @Test
    void onlyKnownLowercaseKeysLoad() {
        assertThatThrownBy(() -> templates.render("nope", Map.of())).hasMessage("no template nope");
        assertThatThrownBy(() -> templates.render("../application", Map.of()))
                .hasMessage("template must be a lowercase key");
        assertThatThrownBy(() -> templates.render(null, Map.of())).isInstanceOf(InvalidEventException.class);
    }

    @Test
    void aTemplateNeedsASubjectLine() {
        assertThatThrownBy(() -> templates.render("no-subject", Map.of())).isInstanceOf(IllegalStateException.class);
    }
}
