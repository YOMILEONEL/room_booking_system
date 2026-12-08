package steve.bookingssystem.payment.service;

import com.stripe.StripeClient;
import com.stripe.exception.StripeException;
import com.stripe.model.checkout.Session;
import com.stripe.param.checkout.SessionCreateParams;
import jakarta.annotation.PostConstruct;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
public class StripeGatewayImpl implements StripeGateway {

    // Short on purpose: createCheckoutSessionUrl calls Stripe while holding a row lock and a DB
    // connection (see docs/stripe-payments.md, "Bekannte Grenzen"), so a hanging Stripe must not
    // block for the SDK defaults (30 s connect / 80 s read).
    static final int CONNECT_TIMEOUT_MS = 5_000;
    static final int READ_TIMEOUT_MS = 15_000;

    // Blank when Stripe isn't configured; StripeServiceImpl checks that before calling in here.
    @Value("${stripe.secret-key}")
    private String secretKey;

    private StripeClient client;

    @PostConstruct
    void init() {
        if (secretKey != null && !secretKey.isBlank()) {
            client = StripeClient.builder()
                    .setApiKey(secretKey)
                    .setConnectTimeout(CONNECT_TIMEOUT_MS)
                    .setReadTimeout(READ_TIMEOUT_MS)
                    .build();
        }
    }

    private StripeClient client() {
        if (client == null) {
            throw new IllegalStateException("Stripe ist auf diesem Server nicht konfiguriert");
        }
        return client;
    }

    @Override
    public Session createSession(SessionCreateParams params) throws StripeException {
        return client().v1().checkout().sessions().create(params);
    }

    @Override
    public Session retrieveSession(String sessionId) throws StripeException {
        return client().v1().checkout().sessions().retrieve(sessionId);
    }
}
