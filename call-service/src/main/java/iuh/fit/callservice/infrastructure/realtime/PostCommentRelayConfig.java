package iuh.fit.callservice.infrastructure.realtime;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.listener.ChannelTopic;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;

@Configuration
public class PostCommentRelayConfig {

    @Bean
    public RedisMessageListenerContainer postCommentListenerContainer(RedisConnectionFactory connectionFactory,
                                                                      PostCommentRelay relay) {
        RedisMessageListenerContainer container = new RedisMessageListenerContainer();
        container.setConnectionFactory(connectionFactory);
        container.addMessageListener(relay, new ChannelTopic(PostCommentRelay.CHANNEL));
        return container;
    }
}
