package no.nav.dagpenger.rapportering.personregister.mediator

import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import no.nav.dagpenger.rapportering.personregister.mediator.db.PersonRepository
import no.nav.dagpenger.rapportering.personregister.mediator.utils.MetrikkerTestUtil.actionTimer
import no.nav.dagpenger.rapportering.personregister.mediator.utils.UUIDv7
import no.nav.dagpenger.rapportering.personregister.modell.hendelser.AnnenMeldegruppeHendelse
import no.nav.dagpenger.rapportering.personregister.modell.hendelser.DagpengerMeldegruppeHendelse
import no.nav.dagpenger.rapportering.personregister.modell.hendelser.MeldepliktHendelse
import org.junit.jupiter.api.Test
import java.time.LocalDateTime
import java.util.UUID

class FremtidigHendelseMediatorTest {
    private val personRepository = mockk<PersonRepository>(relaxed = true)
    private val fremtidigHendelseMediator = FremtidigHendelseMediator(personRepository, actionTimer)
    private val ident = "12345678910"

    @Test
    fun `kan motta fremtidige hendelser`() {
        every { personRepository.finnesPerson(ident) } returns true

        val fremtidigTidspunkt = LocalDateTime.now().plusDays(1)
        fremtidigHendelseMediator.behandle(dagpengerMeldegruppeHendelse(fremtidigTidspunkt))
        fremtidigHendelseMediator.behandle(annenMeldegruppeHendelse(fremtidigTidspunkt))
        fremtidigHendelseMediator.behandle(meldepliktHendelse(fremtidigTidspunkt))

        verify(exactly = 3) { personRepository.lagreFremtidigHendelse(any()) }
    }

    private fun dagpengerMeldegruppeHendelse(
        tidspunkt: LocalDateTime = LocalDateTime.now(),
        referanseId: String = "123",
        korrelasjonsId: UUID = UUIDv7.newUuid(),
    ) = DagpengerMeldegruppeHendelse(
        korrelasjonsId = korrelasjonsId,
        ident = ident,
        motattTidspunkt = tidspunkt,
        referanseId = referanseId,
        startTidspunkt = tidspunkt,
        sluttTidspunkt = null,
        meldegruppeKode = "DAGP",
        harMeldtSeg = false,
    )

    private fun annenMeldegruppeHendelse(
        tidspunkt: LocalDateTime = LocalDateTime.now(),
        referanseId: String = "123",
        korrelasjonsId: UUID = UUIDv7.newUuid(),
    ) = AnnenMeldegruppeHendelse(
        korrelasjonsId = korrelasjonsId,
        ident = ident,
        motattTidspunkt = tidspunkt,
        referanseId = referanseId,
        startTidspunkt = tidspunkt,
        sluttTidspunkt = null,
        meldegruppeKode = "ARBS",
        harMeldtSeg = false,
    )

    private fun meldepliktHendelse(
        tidspunkt: LocalDateTime = LocalDateTime.now(),
        referanseId: String = "123",
        korrelasjonsId: UUID = UUIDv7.newUuid(),
    ) = MeldepliktHendelse(
        korrelasjonsId = korrelasjonsId,
        ident = ident,
        motattTidspunkt = tidspunkt,
        startTidspunkt = tidspunkt,
        sluttTidspunkt = null,
        statusMeldeplikt = true,
        referanseId = referanseId,
        harMeldtSeg = false,
    )
}
