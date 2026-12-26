package com.fintech.core.transfer.internal;

import org.springframework.amqp.core.Binding;
import org.springframework.amqp.core.BindingBuilder;
import org.springframework.amqp.core.DirectExchange;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.core.QueueBuilder;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class RabbitOutboxConfig {

    public static final String OUTBOX_EXCHANGE = "transfer.outbox.exchange";
    public static final String OUTBOX_QUEUE = "transfer.outbox.queue";
    public static final String OUTBOX_ROUTING_KEY = "transfer.outbox.event";

    public static final String OUTBOX_DLX = "transfer.outbox.dlx";
    public static final String OUTBOX_DLQ = "transfer.outbox.dlq";
    public static final String OUTBOX_DLQ_ROUTING_KEY = "transfer.outbox.dlq";

    @Bean
    public DirectExchange transferOutboxExchange() {
        return new DirectExchange(OUTBOX_EXCHANGE, true, false);
    }

    @Bean
    public DirectExchange transferOutboxDlx() {
        return new DirectExchange(OUTBOX_DLX, true, false);
    }

    @Bean
    public Queue transferOutboxQueue() {
        return QueueBuilder.durable(OUTBOX_QUEUE)
                .withArgument("x-dead-letter-exchange", OUTBOX_DLX)
                .withArgument("x-dead-letter-routing-key", OUTBOX_DLQ_ROUTING_KEY)
                .build();
    }

    @Bean
    public Queue transferOutboxDlq() {
        return QueueBuilder.durable(OUTBOX_DLQ).build();
    }

    @Bean
    public Binding transferOutboxBinding(Queue transferOutboxQueue, DirectExchange transferOutboxExchange) {
        return BindingBuilder.bind(transferOutboxQueue).to(transferOutboxExchange).with(OUTBOX_ROUTING_KEY);
    }

    @Bean
    public Binding transferOutboxDlqBinding(Queue transferOutboxDlq, DirectExchange transferOutboxDlx) {
        return BindingBuilder.bind(transferOutboxDlq).to(transferOutboxDlx).with(OUTBOX_DLQ_ROUTING_KEY);
    }
}
