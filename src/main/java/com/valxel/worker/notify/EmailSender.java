package com.valxel.worker.notify;

/** Sends one email; returns the provider's message id. Throws if it wasn't accepted. */
public interface EmailSender {
    String send(String to, Templates.Message message);
}
