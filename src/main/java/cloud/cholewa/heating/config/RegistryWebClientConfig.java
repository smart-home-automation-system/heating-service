package cloud.cholewa.heating.config;

import io.netty.channel.ChannelOption;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.reactive.ReactorClientHttpConnector;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.netty.http.client.HttpClient;
import reactor.netty.resources.ConnectionProvider;

import java.time.Duration;

//The clients of database-service (HAS-232) and weather-service (HAS-547), each with its own timeouts and its own pool -
//not the one of the relays in AppConfig. Built from the injected builder, or the calls would be untraced - and,
//since cholewa-commons 1.10.0 (HAS-298), unlogged: the builder carries Logbook's filter, which
//replaced the handler on the HttpClient (a handler logs outside the chain, without the traceId)
@Configuration
public class RegistryWebClientConfig {

    //Without a limit an idle connection stays in the pool for ever: after a restart of the target,
    //or once conntrack has forgotten it, the next call is written onto a dead socket (the lesson of
    //the gateway, HAS-212). The same limits as there
    static final Duration MAX_IDLE_TIME = Duration.ofMinutes(2);
    static final Duration MAX_LIFE_TIME = Duration.ofMinutes(30);

    //Spring infers only close() and shutdown() as destroy methods, so the pool is named explicitly
    @Bean(destroyMethod = "dispose")
    ConnectionProvider databaseConnectionProvider() {
        return connectionProvider("database-service");
    }

    @Bean
    WebClient databaseWebClient(
        final WebClient.Builder webClientBuilder,
        final ConnectionProvider databaseConnectionProvider,
        final InternalServiceProperties properties
    ) {
        return client(webClientBuilder, databaseConnectionProvider, properties.database());
    }

    //the temperature outside of a room opening left open in the cold (HAS-547)
    @Bean(destroyMethod = "dispose")
    ConnectionProvider weatherConnectionProvider() {
        return connectionProvider("weather-service");
    }

    @Bean
    WebClient weatherWebClient(
        final WebClient.Builder webClientBuilder,
        final ConnectionProvider weatherConnectionProvider,
        final InternalServiceProperties properties
    ) {
        return client(webClientBuilder, weatherConnectionProvider, properties.weather());
    }

    private static ConnectionProvider connectionProvider(final String name) {
        return ConnectionProvider.builder(name)
            .maxIdleTime(MAX_IDLE_TIME)
            .maxLifeTime(MAX_LIFE_TIME)
            .build();
    }

    //the builder is a prototype bean: every injection is a builder of its own, so the two clients share nothing
    private static WebClient client(
        final WebClient.Builder webClientBuilder,
        final ConnectionProvider connectionProvider,
        final InternalServiceProperties.Endpoint endpoint
    ) {
        final HttpClient httpClient = HttpClient.create(connectionProvider)
            .option(ChannelOption.CONNECT_TIMEOUT_MILLIS, Math.toIntExact(endpoint.connectTimeout().toMillis()))
            .responseTimeout(endpoint.responseTimeout());

        return webClientBuilder
            .baseUrl(endpoint.url())
            .clientConnector(new ReactorClientHttpConnector(httpClient))
            .build();
    }
}
