package com.valxel.worker.notify;

import software.amazon.awssdk.services.sesv2.SesV2Client;
import software.amazon.awssdk.services.sesv2.model.SendEmailRequest;

/** Plain-text email through Amazon SES (v2 API). */
class SesEmailSender implements EmailSender {

    private final SesV2Client ses;
    private final String from;
    private final String configurationSet;

    SesEmailSender(SesV2Client ses, String from, String configurationSet) {
        this.ses = ses;
        this.from = from;
        this.configurationSet = configurationSet;
    }

    @Override
    public String send(String to, Templates.Message message) {
        SendEmailRequest.Builder request = SendEmailRequest.builder()
                .fromEmailAddress(from)
                .destination(d -> d.toAddresses(to))
                .content(c -> c.simple(s -> s
                        .subject(t -> t.data(message.subject()).charset("UTF-8"))
                        .body(b -> b.text(t -> t.data(message.body()).charset("UTF-8")))));
        if (configurationSet != null && !configurationSet.isBlank()) {
            request.configurationSetName(configurationSet); // bounces and complaints, tracked by SES
        }
        return ses.sendEmail(request.build()).messageId();
    }
}
