package com.valxel.worker.notify;

import io.opentelemetry.api.OpenTelemetry;
import io.opentelemetry.instrumentation.awssdk.v2_2.AwsSdkTelemetry;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import software.amazon.awssdk.http.urlconnection.UrlConnectionHttpClient;
import software.amazon.awssdk.services.sesv2.SesV2Client;

/**
 * How email leaves (app.notify.sender): {@code ses} through Amazon SES, signed by the pod's own IAM
 * role (EKS Pod Identity, allowed ses:SendEmail on the from identity only), never keys; {@code log}
 * (dev and CI) logs that a message was sent, without its address or content.
 */
@Configuration(proxyBeanMethods = false)
public class EmailConfig {

    private static final Logger log = LoggerFactory.getLogger(EmailConfig.class);

    @Bean
    EmailSender emailSender(
            @Value("${app.notify.sender:log}") String sender,
            @Value("${app.notify.from:}") String from,
            @Value("${app.notify.configuration-set:}") String configurationSet,
            ObjectProvider<OpenTelemetry> openTelemetry) {
        return switch (sender) {
            case "log" -> (to, message) -> {
                log.info("email sent (log sender)");
                return "log-" + UUID.randomUUID();
            };
            case "ses" -> {
                if (from.isBlank()) {
                    throw new IllegalStateException("app.notify.sender=ses needs app.notify.from (NOTIFY_FROM)");
                }
                SesV2Client ses = SesV2Client.builder()
                        .httpClientBuilder(UrlConnectionHttpClient.builder())
                        .overrideConfiguration(c -> c.addExecutionInterceptor(AwsSdkTelemetry.create(
                                openTelemetry.getIfAvailable(OpenTelemetry::noop)).createExecutionInterceptor()))
                        .build();
                yield new SesEmailSender(ses, from, configurationSet);
            }
            default -> throw new IllegalStateException("Unknown app.notify.sender " + sender + ": use ses or log");
        };
    }
}
