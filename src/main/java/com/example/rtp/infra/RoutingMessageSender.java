package com.example.rtp.infra;

import java.util.Map;

/**
 * Picks the transport from the outbox destination: {@code fileact:<channel>} goes to the FileAct directory
 * drop, anything else is an MQ queue name.
 */
class RoutingMessageSender implements MessageSender {

    static final String FILEACT_PREFIX = "fileact:";
    /** The header whose value names the FileAct file. */
    static final String MESSAGE_ID_HEADER = "rtpMessageId";

    private final MessageSender mq;
    private final FileActOutbox fileAct;

    RoutingMessageSender(MessageSender mq, FileActOutbox fileAct) {
        this.mq = mq;
        this.fileAct = fileAct;
    }

    @Override
    public void send(String destination, String payload, Map<String, String> headers) {
        if (destination.startsWith(FILEACT_PREFIX)) {
            fileAct.write(destination.substring(FILEACT_PREFIX.length()), headers.get(MESSAGE_ID_HEADER), payload);
        } else {
            mq.send(destination, payload, headers);
        }
    }
}
