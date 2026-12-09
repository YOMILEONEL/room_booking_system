package steve.bookingssystem.discount.Controller;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import steve.bookingssystem.discount.model.DiscountCodeRequestDTO;
import steve.bookingssystem.discount.model.DiscountCodeResponseDTO;
import steve.bookingssystem.discount.model.MyDiscountCodeDTO;
import steve.bookingssystem.discount.service.DiscountCodeService;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/discount-code")
@Tag(name = "Rabattcodes", description = "Rabattcode-Verwaltung (nur Admin), eigene persönliche Codes (/mine) - nicht für Organisationen einlösbar")
@SecurityRequirement(name = "bearerAuth")
public class DiscountCodeController {

    @Autowired
    private DiscountCodeService discountCodeService;

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(summary = "Rabattcode anlegen",
            description = "Prozentual oder absolut, mit Gültigkeitszeitraum. Optional mit customerEmail an einen Kunden "
                    + "gebunden (nur dieser kann ihn einmal einlösen); ohne customerEmail ein allgemeiner Code.")
    @ApiResponses({
            @ApiResponse(responseCode = "201", description = "Rabattcode angelegt"),
            @ApiResponse(responseCode = "400", description = "Ungültige Eingabe, unbekannte Kunden-E-Mail oder Konto ist kein Kunde (Admin/Organisation)"),
            @ApiResponse(responseCode = "401", description = "Nicht eingeloggt oder Token ungültig"),
            @ApiResponse(responseCode = "403", description = "Kein Admin-Konto")
    })
    public DiscountCodeResponseDTO create(@Valid @RequestBody DiscountCodeRequestDTO request) {
        return DiscountCodeResponseDTO.from(discountCodeService.create(request.toEntity(), request.getCustomerEmail()));
    }

    @GetMapping
    @Operation(summary = "Alle Rabattcodes abrufen",
            description = "Alle Codes inkl. abgelaufener und eingelöster, nach Gültig-bis absteigend, mit Status, Kunde und Einlösung.")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "Rabattcode-Liste geliefert"),
            @ApiResponse(responseCode = "401", description = "Nicht eingeloggt oder Token ungültig"),
            @ApiResponse(responseCode = "403", description = "Kein Admin-Konto")
    })
    public List<DiscountCodeResponseDTO> getAll() {
        LocalDate today = LocalDate.now();
        return discountCodeService.findAll().stream().map(c -> DiscountCodeResponseDTO.from(c, today)).toList();
    }

    @GetMapping("/mine")
    @Operation(summary = "Meine persönlichen Rabattcodes",
            description = "Eigene kundengebundene Codes mit Status ACTIVE oder SCHEDULED, nach Gültig-bis aufsteigend. "
                    + "Admins und Organisationen erhalten eine leere Liste.")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "Liste der eigenen Rabattcodes (ggf. leer)"),
            @ApiResponse(responseCode = "401", description = "Nicht eingeloggt oder Token ungültig")
    })
    public List<MyDiscountCodeDTO> getMine() {
        LocalDate today = LocalDate.now();
        return discountCodeService.findMine().stream().map(c -> MyDiscountCodeDTO.from(c, today)).toList();
    }

    @DeleteMapping("/{id}")
    @Operation(summary = "Rabattcode löschen", description = "Eingelöste Codes können nicht gelöscht werden (409).")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "Rabattcode gelöscht"),
            @ApiResponse(responseCode = "401", description = "Nicht eingeloggt oder Token ungültig"),
            @ApiResponse(responseCode = "403", description = "Kein Admin-Konto"),
            @ApiResponse(responseCode = "404", description = "Rabattcode nicht gefunden"),
            @ApiResponse(responseCode = "409", description = "Rabattcode wurde bereits eingelöst")
    })
    public void delete(@Parameter(description = "ID des Rabattcodes") @PathVariable UUID id) {
        discountCodeService.delete(id);
    }

}
