package io.github.wuhanhao456.wayfellow.client;

import java.util.concurrent.CompletionStage;

interface BridgeChannel {
    boolean isOpen();

    CompletionStage<Void> sendText(String message);

    CompletionStage<Void> sendClose(int statusCode, String reason);
}
