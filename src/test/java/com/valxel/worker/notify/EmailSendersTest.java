package com.valxel.worker.notify;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.opentelemetry.api.OpenTelemetry;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.ObjectProvider;
import software.amazon.awssdk.services.sesv2.SesV2Client;
import software.amazon.awssdk.services.sesv2.model.SendEmailRequest;
import software.amazon.awssdk.services.sesv2.model.SendEmailResponse;

class EmailSendersTest {

    private final Templates.Message message = new Templates.Message("Hi", "Body");

    @SuppressWarnings("unchecked")
    private static ObjectProvider<OpenTelemetry> otel() {
        ObjectProvider<OpenTelemetry> p = mock(ObjectProvider.class);
        when(p.getIfAvailable(any())).thenReturn(OpenTelemetry.noop());
        return p;
    }

    @Test
    void sesSendsPlainTextFromTheIdentityInTheConfigurationSet() {
        SesV2Client ses = mock(SesV2Client.class);
        when(ses.sendEmail(any(SendEmailRequest.class))).thenReturn(SendEmailResponse.builder().messageId("m-1").build());
        assertThat(new SesEmailSender(ses, "noreply@example.com", "tracking").send("ada@example.com", message))
                .isEqualTo("m-1");
        ArgumentCaptor<SendEmailRequest> sent = ArgumentCaptor.forClass(SendEmailRequest.class);
        verify(ses).sendEmail(sent.capture());
        assertThat(sent.getValue().fromEmailAddress()).isEqualTo("noreply@example.com");
        assertThat(sent.getValue().destination().toAddresses()).containsExactly("ada@example.com");
        assertThat(sent.getValue().content().simple().subject().data()).isEqualTo("Hi");
        assertThat(sent.getValue().content().simple().body().text().data()).isEqualTo("Body");
        assertThat(sent.getValue().content().simple().body().html()).isNull();
        assertThat(sent.getValue().configurationSetName()).isEqualTo("tracking");
    }

    @Test
    void noConfigurationSetIsLeftOut() {
        SesV2Client ses = mock(SesV2Client.class);
        when(ses.sendEmail(any(SendEmailRequest.class))).thenReturn(SendEmailResponse.builder().messageId("m-2").build());
        new SesEmailSender(ses, "noreply@example.com", "").send("ada@example.com", message);
        ArgumentCaptor<SendEmailRequest> sent = ArgumentCaptor.forClass(SendEmailRequest.class);
        verify(ses).sendEmail(sent.capture());
        assertThat(sent.getValue().configurationSetName()).isNull();
    }

    @Test
    void theSenderIsChosenBySetting() {
        EmailConfig config = new EmailConfig();
        assertThat(config.emailSender("log", "", "", otel()).send("ada@example.com", message)).startsWith("log-");
        assertThatThrownBy(() -> config.emailSender("ses", "", "", otel()))
                .hasMessageContaining("needs app.notify.from");
        assertThatThrownBy(() -> config.emailSender("smtp", "", "", otel())).hasMessageContaining("Unknown app.notify.sender");
        System.setProperty("aws.region", "us-east-1");
        try {
            assertThat(config.emailSender("ses", "noreply@example.com", "", otel())).isInstanceOf(SesEmailSender.class);
        } finally {
            System.clearProperty("aws.region");
        }
    }
}
