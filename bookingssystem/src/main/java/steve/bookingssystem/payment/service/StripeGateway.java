package steve.bookingssystem.payment.service;

import com.stripe.exception.StripeException;
import com.stripe.model.checkout.Session;
import com.stripe.param.checkout.SessionCreateParams;

/**
 * Dünne Naht um die Stripe-API, damit StripeServiceImpl ohne Netzwerk testbar ist.
 * Enthält bewusst keine Geschäftslogik.
 */
public interface StripeGateway {

    Session createSession(SessionCreateParams params) throws StripeException;

    Session retrieveSession(String sessionId) throws StripeException;
}
