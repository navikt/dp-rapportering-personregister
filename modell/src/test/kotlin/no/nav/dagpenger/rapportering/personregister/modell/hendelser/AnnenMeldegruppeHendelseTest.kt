package no.nav.dagpenger.rapportering.personregister.modell.hendelser

import io.kotest.matchers.shouldBe
import no.nav.dagpenger.rapportering.personregister.modell.Status
import no.nav.dagpenger.rapportering.personregister.modell.helper.annenMeldegruppeHendelse
import no.nav.dagpenger.rapportering.personregister.modell.helper.arbeidssøker
import no.nav.dagpenger.rapportering.personregister.modell.helper.dagpengerMeldegruppeHendelse
import no.nav.dagpenger.rapportering.personregister.modell.helper.testPerson
import org.junit.jupiter.api.Test
import java.time.LocalDateTime

class AnnenMeldegruppeHendelseTest {
    private val nå = LocalDateTime.now()
    private val tidligere = nå.minusDays(2)

    @Test
    fun `Ignorer hendelsen der den gjelder tilbake i tid`() =
        testPerson {
            behandle(dagpengerMeldegruppeHendelse(startTidspunkt = nå))
            behandle(annenMeldegruppeHendelse(startTidspunkt = tidligere, sluttTidspunkt = nå.minusDays(1)))

            meldegruppe shouldBe "DAGP"
        }

    @Test
    fun `Ikke ignorer hendelse der startTidspunkt gjelder tilbake i tid, men sluttTidspunkt ikke er satt`() =
        testPerson {
            behandle(dagpengerMeldegruppeHendelse(startTidspunkt = nå))
            behandle(annenMeldegruppeHendelse(startTidspunkt = tidligere, sluttTidspunkt = null))

            meldegruppe shouldBe "ARBS"
        }

    @Test
    fun `behandler hendelsen`() =
        testPerson {
            behandle(dagpengerMeldegruppeHendelse(startTidspunkt = tidligere))
            behandle(annenMeldegruppeHendelse(startTidspunkt = nå))

            meldegruppe shouldBe "ARBS"
        }

    @Test
    fun `behandler flere hendelser i riktig rekkefølge`() =
        testPerson {
            behandle(dagpengerMeldegruppeHendelse(startTidspunkt = nå.minusDays(2)))
            behandle(annenMeldegruppeHendelse(startTidspunkt = nå.minusDays(1)))
            behandle(dagpengerMeldegruppeHendelse(startTidspunkt = nå))
            behandle(annenMeldegruppeHendelse(startTidspunkt = nå.minusDays(1), sluttTidspunkt = nå))
            behandle(annenMeldegruppeHendelse(startTidspunkt = nå.minusDays(1), sluttTidspunkt = nå.minusMinutes(1)))

            meldegruppe shouldBe "DAGP"
        }

    @Test
    fun `behandler hendelse med samme startTidspunkt som eksisterende`() =
        testPerson {
            behandle(annenMeldegruppeHendelse(startTidspunkt = nå))
            behandle(dagpengerMeldegruppeHendelse(startTidspunkt = nå))

            meldegruppe shouldBe "DAGP"
        }

    @Test
    fun `oppdaterer status når krav ikke oppfylles`() =
        arbeidssøker {
            behandle(annenMeldegruppeHendelse(startTidspunkt = nå))

            status shouldBe Status.IKKE_DAGPENGERBRUKER
        }
}
