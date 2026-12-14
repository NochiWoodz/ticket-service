package cl.duoc.tickets.mensajeria;

import cl.duoc.tickets.config.AppProperties;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.amqp.core.*;
import org.springframework.amqp.rabbit.connection.ConnectionFactory;
import org.springframework.amqp.rabbit.core.RabbitAdmin;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.amqp.support.converter.Jackson2JsonMessageConverter;
import org.springframework.amqp.support.converter.MessageConverter;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Topologia RabbitMQ:
 *
 *   tickets.exchange (direct) --[tickets.cola1]--> tickets.cola1
 *                                                     | (mensaje rechazado / expirado)
 *                                                     v  dead-letter
 *                                               tickets.cola2.errores
 *
 * Ambas colas son durables (sobreviven a un reinicio del broker) y los mensajes se envian persistentes.
 */
@Configuration
public class RabbitConfig {

    @Bean
    public DirectExchange ticketsExchange(AppProperties p) {
        return ExchangeBuilder.directExchange(p.rabbit().exchange()).durable(true).build();
    }

    @Bean
    public Queue cola1(AppProperties p) {
        return QueueBuilder.durable(p.rabbit().cola1())
                // si un consumidor rechaza un mensaje (basicReject/Nack sin requeue), RabbitMQ lo mueve a la cola 2
                .deadLetterExchange("")
                .deadLetterRoutingKey(p.rabbit().cola2())
                .build();
    }

    @Bean
    public Queue cola2(AppProperties p) {
        return QueueBuilder.durable(p.rabbit().cola2()).build();
    }

    @Bean
    public Binding bindingCola1(Queue cola1, DirectExchange ticketsExchange, AppProperties p) {
        return BindingBuilder.bind(cola1).to(ticketsExchange).with(p.rabbit().routingKey());
    }

    @Bean
    public MessageConverter jsonMessageConverter(ObjectMapper objectMapper) {
        return new Jackson2JsonMessageConverter(objectMapper);
    }

    @Bean
    public RabbitAdmin rabbitAdmin(ConnectionFactory cf) {
        RabbitAdmin admin = new RabbitAdmin(cf);
        admin.setIgnoreDeclarationExceptions(true);
        return admin;
    }

    @Bean
    public RabbitTemplate rabbitTemplate(ConnectionFactory cf, MessageConverter jsonMessageConverter) {
        RabbitTemplate t = new RabbitTemplate(cf);
        t.setMessageConverter(jsonMessageConverter);
        t.setMandatory(true);   // mensajes no enrutables vuelven al productor (ReturnsCallback)
        return t;
    }
}
