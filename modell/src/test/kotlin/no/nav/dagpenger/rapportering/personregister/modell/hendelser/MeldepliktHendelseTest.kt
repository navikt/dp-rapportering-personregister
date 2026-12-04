package no.nav.dagpenger.rapportering.personregister.modell.hendelser

import io.kotest.matchers.shouldBe
import no.nav.dagpenger.rapportering.personregister.modell.Status
import no.nav.dagpenger.rapportering.personregister.modell.helper.arbeidssøker
import no.nav.dagpenger.rapportering.personregister.modell.helper.meldepliktHendelse
import no.nav.dagpenger.rapportering.personregister.modell.helper.testPerson
import org.junit.jupiter.api.Test
import java.time.LocalDateTime

class MeldepliktHendelseTest {
    private val nå = LocalDateTime.now()
    private val tidligere = nå.minusDays(2)

    @Test
    fun `Ignorer hendelsen der den gjelder tilbake i tid`() =
        testPerson {
            behandle(meldepliktHendelse(startTidspunkt = nå, status = true))
            behandle(meldepliktHendelse(startTidspunkt = tidligere, sluttTidspunkt = nå.minusDays(1), status = false))

            meldeplikt shouldBe true
        }

    @Test
    fun `Ikke ignorer hendelse der startTidspunkt gjelder tilbake i tid, men sluttTidspunkt ikke er satt`() =
        testPerson {
            behandle(meldepliktHendelse(startTidspunkt = nå, status = true))
            behandle(meldepliktHendelse(startTidspunkt = tidligere, sluttTidspunkt = null, status = false))

            meldeplikt shouldBe false
        }

    @Test
    fun `behandler hendelsen`() =
        testPerson {
            behandle(meldepliktHendelse(startTidspunkt = tidligere, status = true))
            behandle(meldepliktHendelse(startTidspunkt = nå, status = false))

            meldeplikt shouldBe false
        }

    @Test
    fun `behandler flere hendelser i riktig rekkefølge`() =
        testPerson {
            behandle(meldepliktHendelse(startTidspunkt = nå, status = false))
            behandle(meldepliktHendelse(startTidspunkt = nå.minusDays(1), status = false))
            behandle(meldepliktHendelse(startTidspunkt = nå.plusDays(2), status = true))
            behandle(meldepliktHendelse(startTidspunkt = nå.minusDays(2), sluttTidspunkt = nå, status = false))
            behandle(meldepliktHendelse(startTidspunkt = nå.minusDays(2), sluttTidspunkt = nå.minusMinutes(1), status = false))

            meldeplikt shouldBe true
        }

    @Test
    fun `behandler hendelse med samme startTidspunkt som eksisterende`() =
        testPerson {
            behandle(meldepliktHendelse(startTidspunkt = nå, status = true))
            behandle(meldepliktHendelse(startTidspunkt = nå, status = false))

            meldeplikt shouldBe false
        }

    @Test
    fun `oppdaterer status når krav oppfylles`() =
        arbeidssøker {
            setMeldegruppe("DAGP")
            behandle(meldepliktHendelse(startTidspunkt = nå, status = true))

            status shouldBe Status.DAGPENGERBRUKER
        }

    @Test
    fun `oppdaterer status når krav ikke oppfylles`() =
        arbeidssøker {
            behandle(meldepliktHendelse(startTidspunkt = nå, status = false))

            status shouldBe Status.IKKE_DAGPENGERBRUKER
        }

    @Test
    fun `håndterer tom liste av hendelser`() =
        testPerson {
            meldegruppe shouldBe null
        }
}
