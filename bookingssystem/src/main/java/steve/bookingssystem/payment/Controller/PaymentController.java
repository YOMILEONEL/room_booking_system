package steve.bookingssystem.payment.Controller;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import steve.bookingssystem.payment.model.CheckoutSessionResponse;
import steve.bookingssystem.payment.model.DuplicatePaymentDTO;
import steve.bookingssystem.payment.model.PaymentResponseDTO;
import steve.bookingssystem.payment.service.PaymentService;
import steve.bookingssystem.payment.service.StripeService;

import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/payment")
@Tag(name = "Zahlungen", description = "Zahlung je Buchung (offen/bezahlt) - siehe docs/stripe-payments.md für den Bezahlvorgang")
@SecurityRequirement(name = "bearerAuth")
public class PaymentController {

    @Autowired
    private PaymentService paymentService;
    @Autowired
    private StripeService stripeService;

    @GetMapping("/booking/{bookingId}")
    @Operation(summary = "Zahlung zu einer Buchung abrufen")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "Zahlung geliefert"),
            @ApiResponse(responseCode = "401", description = "Nicht eingeloggt oder Token ungültig"),
            @ApiResponse(responseCode = "403", description = "Fremde Buchung, kein Admin"),
            @ApiResponse(responseCode = "404", description = "Buchung oder Zahlung nicht gefunden")
    })
    public PaymentResponseDTO getForBooking(@Parameter(description = "bookingId der Buchung") @PathVariable UUID bookingId) {
        return paymentService.getForBooking(bookingId);
    }

    @PostMapping("/{id}/checkout-session")
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(summary = "Stripe-Checkout starten",
            description = "Legt eine Stripe Checkout Session für diese Zahlung an und liefert die URL der " +
                    "von Stripe gehosteten Bezahlseite - die aufrufende Seite leitet den Browser dorthin " +
                    "weiter. Ist für die Zahlung schon eine offene Session vorhanden, wird deren URL erneut " +
                    "geliefert statt einer neuen Session (Gültigkeit 30 Minuten). " +
                    "Die Zahlung wird erst durch den Stripe-Webhook auf PAID gesetzt, nicht durch " +
                    "diesen Aufruf selbst. Nach Zahlung oder Abbruch kehrt Stripe auf die Zahlungsseite " +
                    "der Buchung zurück (/bookings/{bookingId}/payment?payment=success bzw. cancelled) (siehe docs/stripe-payments.md).")
    @ApiResponses({
            @ApiResponse(responseCode = "201", description = "Checkout-URL geliefert"),
            @ApiResponse(responseCode = "401", description = "Nicht eingeloggt oder Token ungültig"),
            @ApiResponse(responseCode = "403", description = "Fremde Buchung, kein Admin"),
            @ApiResponse(responseCode = "404", description = "Zahlung nicht gefunden"),
            @ApiResponse(responseCode = "409", description = "Zahlung bereits bestätigt, Stripe nicht konfiguriert, " +
                    "Checkout nicht startbar, oder die Session wurde bei Stripe schon bezahlt und die " +
                    "Bestätigung steht noch aus (\"Zahlung wird gerade bestätigt\")")
    })
    public CheckoutSessionResponse createCheckoutSession(@Parameter(description = "ID der Zahlung") @PathVariable UUID id) {
        return new CheckoutSessionResponse(stripeService.createCheckoutSessionUrl(id));
    }

    @PutMapping("/{id}/confirm")
    @Operation(summary = "Zahlung manuell bestätigen (nur Admin, technischer Override)",
            description = "Setzt die Zahlung auf PAID und erzeugt dabei automatisch eine Rechnung - genau " +
                    "wie der Stripe-Webhook. Im Normalbetrieb übernimmt Stripe das automatisch; dieser " +
                    "Endpunkt ist ein bewusst nicht in der Admin-Oberfläche verdrahteter Fallback für Fälle, " +
                    "die Stripe nicht abdeckt (z. B. eine vor Ort bar bezahlte Buchung).")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "Zahlung bestätigt, Rechnung erzeugt"),
            @ApiResponse(responseCode = "401", description = "Nicht eingeloggt oder Token ungültig"),
            @ApiResponse(responseCode = "403", description = "Kein Admin-Konto"),
            @ApiResponse(responseCode = "404", description = "Zahlung nicht gefunden"),
            @ApiResponse(responseCode = "409", description = "Zahlung bereits bestätigt")
    })
    public PaymentResponseDTO confirmPayment(@Parameter(description = "ID der Zahlung") @PathVariable UUID id) {
        return paymentService.confirmPayment(id);
    }

    @GetMapping("/duplicates")
    @Operation(summary = "Doppelzahlungen auflisten (nur Admin)",
            description = "Zweite, bezahlte Stripe-Sessions für bereits bezahlte Zahlungen, neueste zuerst. " +
                    "Diese Beträge müssen manuell im Stripe-Dashboard erstattet werden (siehe docs/stripe-payments.md).")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "Liste geliefert (ggf. leer)"),
            @ApiResponse(responseCode = "401", description = "Nicht eingeloggt oder Token ungültig"),
            @ApiResponse(responseCode = "403", description = "Kein Admin-Konto")
    })
    public List<DuplicatePaymentDTO> listDuplicates() {
        return paymentService.listDuplicates();
    }

    @PutMapping("/duplicates/{id}/resolve")
    @Operation(summary = "Doppelzahlung als erledigt markieren (nur Admin)",
            description = "Setzt resolvedAt, nachdem der Betrag manuell erstattet wurde. Idempotent: " +
                    "eine bereits erledigte Doppelzahlung bleibt unverändert.")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "Doppelzahlung (jetzt) als erledigt markiert"),
            @ApiResponse(responseCode = "401", description = "Nicht eingeloggt oder Token ungültig"),
            @ApiResponse(responseCode = "403", description = "Kein Admin-Konto"),
            @ApiResponse(responseCode = "404", description = "Doppelzahlung nicht gefunden")
    })
    public DuplicatePaymentDTO resolveDuplicate(@Parameter(description = "ID der Doppelzahlung") @PathVariable UUID id) {
        return paymentService.resolveDuplicate(id);
    }

}
