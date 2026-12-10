package no.nav.dagpenger.rapportering.personregister.mediator.service

import ch.qos.logback.classic.Level
import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import com.github.navikt.tbd_libs.rapids_and_rivers.asLocalDateTime
import com.github.navikt.tbd_libs.rapids_and_rivers.test_support.TestRapid
import io.kotest.assertions.throwables.shouldNotThrowAny
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.runBlocking
import no.nav.dagpenger.rapportering.personregister.mediator.connector.ArbeidssøkerConnector
import no.nav.dagpenger.rapportering.personregister.mediator.connector.ArbeidssøkerperiodeResponse
import no.nav.dagpenger.rapportering.personregister.mediator.connector.HendelseResponse
import no.nav.dagpenger.rapportering.personregister.mediator.connector.MeldekortregisterConnector
import no.nav.dagpenger.rapportering.personregister.mediator.db.MeldingerRepository
import no.nav.dagpenger.rapportering.personregister.mediator.db.PersonRepository
import no.nav.dagpenger.rapportering.personregister.mediator.utils.MetrikkerTestUtil.avsluttetArbeidssøkerperiodeMetrikker
import no.nav.dagpenger.rapportering.personregister.mediator.utils.UUIDv7
import no.nav.dagpenger.rapportering.personregister.modell.AnsvarligSystem
import no.nav.dagpenger.rapportering.personregister.modell.Arbeidssøkerperiode
import no.nav.dagpenger.rapportering.personregister.modell.Arbeidssøkerperiode.ÅrsakTilUtmelding
import no.nav.dagpenger.rapportering.personregister.modell.Person
import no.nav.dagpenger.rapportering.personregister.modell.Status
import org.junit.jupiter.api.Test
import org.slf4j.LoggerFactory
import tools.jackson.databind.ObjectMapper
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId

class ArbeidssøkerServiceTest {
    private val rapidsConnection = TestRapid()
    private val personRepository = mockk<PersonRepository>(relaxed = true)
    private val arbeidssøkerConnector = mockk<ArbeidssøkerConnector>(relaxed = true)
    private val meldekortregisterConnector = mockk<MeldekortregisterConnector>(relaxed = true)
    private val meldingerRepository = mockk<MeldingerRepository>(relaxed = true)

    private val arbeidssøkerService =
        ArbeidssøkerService(
            personRepository = personRepository,
            arbeidssøkerConnector = arbeidssøkerConnector,
            meldekortregisterConnector = meldekortregisterConnector,
            rapidsConnection = { rapidsConnection },
            avsluttetArbeidssøkerperiodeMetrikker,
            meldingerRepository,
        )

    private val ident = "12345678901"
    private val periodeId = UUIDv7.newUuid()
    private val startet = LocalDateTime.now().minusWeeks(3)
    private val avregistrertTidspunkt = LocalDateTime.now().minusDays(1)

    @Test
    fun `kan hente siste arbeidssøkerperiode`() {
        val startet =
            LocalDateTime
                .now()
                .minusWeeks(3)
                .atZone(ZoneId.of("Europe/Oslo"))
                .toOffsetDateTime()
        val avsluttet = avregistrertTidspunkt.atZone(ZoneId.of("Europe/Oslo")).toOffsetDateTime()

        val response1 =
            ArbeidssøkerperiodeResponse(
                periodeId = UUIDv7.newUuid(),
                startet = startet,
                avsluttet = avsluttet,
                hendelser = emptyList(),
            )
        val response2 =
            ArbeidssøkerperiodeResponse(
                periodeId = UUIDv7.newUuid(),
                startet = avsluttet,
                avsluttet = null,
                hendelser = emptyList(),
            )
        // hentArbeidssøkerperioder returnerer perioder sortert i synkende rekkefølge etter startdato,
        // så vi må legge response2 først for å teste at hentSisteArbeidssøkerperiode henter den siste perioden
        coEvery { arbeidssøkerConnector.hentArbeidssøkerperioder(ident) } returns listOf(response2, response1)

        val periode = runBlocking { arbeidssøkerService.hentSisteArbeidssøkerperiode(ident) }!!

        periode.periodeId shouldBe response2.periodeId
        periode.startTidspunkt shouldBe response2.startet.toLocalDateTime()
        periode.sluttTidspunkt shouldBe null
        periode.sisteBekreftelsestidspunkt shouldBe null
    }

    @Test
    fun `kan hente arbeidssøkerperioder`() {
        val startet =
            LocalDateTime
                .now()
                .minusWeeks(3)
                .atZone(ZoneId.of("Europe/Oslo"))
                .toOffsetDateTime()
        val avsluttet = avregistrertTidspunkt.atZone(ZoneId.of("Europe/Oslo")).toOffsetDateTime()
        val sisteBekreftelse = avregistrertTidspunkt.minusDays(1).atZone(ZoneId.of("Europe/Oslo")).toOffsetDateTime()

        val response1 =
            ArbeidssøkerperiodeResponse(
                periodeId = UUIDv7.newUuid(),
                startet = startet,
                avsluttet = avsluttet,
                hendelser =
                    listOf(
                        HendelseResponse(
                            type = "BEKREFTELSE_V1",
                            tidspunkt = sisteBekreftelse,
                        ),
                    ),
            )
        val response2 =
            ArbeidssøkerperiodeResponse(
                periodeId = UUIDv7.newUuid(),
                startet = avsluttet,
                avsluttet = null,
                hendelser = emptyList(),
            )

        // hentArbeidssøkerperioder returnerer perioder sortert i synkende rekkefølge etter startdato
        coEvery { arbeidssøkerConnector.hentArbeidssøkerperioder(ident) } returns listOf(response2, response1)

        val perioder = runBlocking { arbeidssøkerService.hentArbeidssøkerperioder(ident) }

        perioder.size shouldBe 2
        perioder[0].periodeId shouldBe response2.periodeId
        perioder[0].startTidspunkt shouldBe response2.startet.toLocalDateTime()
        perioder[0].sluttTidspunkt shouldBe null
        perioder[0].sisteBekreftelsestidspunkt shouldBe null
        perioder[1].periodeId shouldBe response1.periodeId
        perioder[1].startTidspunkt shouldBe response1.startet.toLocalDateTime()
        perioder[1].sluttTidspunkt shouldBe response1.avsluttet!!.toLocalDateTime()
        perioder[1].sisteBekreftelsestidspunkt shouldBe sisteBekreftelse.toLocalDateTime()
    }

    @Test
    fun `publiserer melding med årsak fra repository og fastsattMeldedato fra meldekort når ansvarligSystem = DP og inkrementer metrikk`() {
        val metrikk = avsluttetArbeidssøkerperiodeMetrikker.avsluttetArbeidssøkerperiodeSendt.count()
        runBlocking {
            val forventetMeldedato = LocalDate.now().minusDays(1)
            val person = person(ansvarligSystem = AnsvarligSystem.DP)

            every { personRepository.hentPerson(ident) } returns person
            coEvery { arbeidssøkerConnector.hentArbeidssøkerperioder(ident) } returns
                listOf(
                    ArbeidssøkerperiodeResponse(
                        periodeId = periodeId,
                        startet = startet.atZone(ZoneId.of("Europe/Oslo")).toOffsetDateTime(),
                        avsluttet = avregistrertTidspunkt.atZone(ZoneId.of("Europe/Oslo")).toOffsetDateTime(),
                        hendelser = emptyList(),
                    ),
                )
            every {
                personRepository.hentÅrsakTilUtmelding(
                    periodeId,
                    ident,
                )
            } returns
                ÅrsakTilUtmelding.UTMELDT_PÅ_MELDEKORT

            coEvery {
                meldekortregisterConnector.hentSisteFastsattMeldedato(
                    ident,
                    ÅrsakTilUtmelding.UTMELDT_PÅ_MELDEKORT,
                    any(),
                )
            } returns forventetMeldedato

            val korrelasjonsId = UUIDv7.newUuid()
            arbeidssøkerService.publiserAvsluttetArbeidssøkerperiode(person.ident, periodeId, korrelasjonsId)

            coVerify(exactly = 1) {
                meldekortregisterConnector.hentSisteFastsattMeldedato(
                    ident,
                    ÅrsakTilUtmelding.UTMELDT_PÅ_MELDEKORT,
                    avregistrertTidspunkt.toLocalDate(),
                )
            }

            rapidsConnection.inspektør.size shouldBe 1
            with(rapidsConnection.inspektør.message(0)) {
                this["@event_name"].asString() shouldBe "avsluttet_arbeidssokerperiode"
                this["ident"].asString() shouldBe ident
                this["periodeId"].asString() shouldBe periodeId.toString()
                this["avregistrertTidspunkt"].asLocalDateTime() shouldBe avregistrertTidspunkt
                this["årsak"].asString() shouldBe ÅrsakTilUtmelding.UTMELDT_PÅ_MELDEKORT.dbValue
                LocalDate.parse(this["fastsattMeldedato"].asString()) shouldBe forventetMeldedato
            }

            verify(exactly = 0) { personRepository.lagreÅrsakTilUtmelding(any(), any(), any()) }
            verify(exactly = 1) {
                meldingerRepository.lagreUtgåendeMelding(
                    korrelasjonsId,
                    ident,
                    match { melding ->
                        with(ObjectMapper().readTree(melding)) {
                            this["@event_name"].asString() == "avsluttet_arbeidssokerperiode" &&
                                this["ident"].asString() == ident &&
                                this["periodeId"].asString() == periodeId.toString() &&
                                this["avregistrertTidspunkt"].asLocalDateTime() == avregistrertTidspunkt &&
                                this["årsak"].asString() == ÅrsakTilUtmelding.UTMELDT_PÅ_MELDEKORT.dbValue &&
                                LocalDate.parse(this["fastsattMeldedato"].asString()) == forventetMeldedato
                        }
                    },
                )
            }

            avsluttetArbeidssøkerperiodeMetrikker.avsluttetArbeidssøkerperiodeSendt.count() shouldBe metrikk + 1
        }
    }

    @Test
    fun `lagrer årsak som UTMELDT_I_ARBEIDSSØKERREGISTERET når årsak til utmelding ikke finnes fra før av`() {
        runBlocking {
            val person = person(ansvarligSystem = AnsvarligSystem.DP)
            every { personRepository.hentPerson(ident) } returns person
            coEvery { arbeidssøkerConnector.hentArbeidssøkerperioder(ident) } returns
                listOf(
                    ArbeidssøkerperiodeResponse(
                        periodeId = periodeId,
                        startet = startet.atZone(ZoneId.of("Europe/Oslo")).toOffsetDateTime(),
                        avsluttet = avregistrertTidspunkt.atZone(ZoneId.of("Europe/Oslo")).toOffsetDateTime(),
                        hendelser = emptyList(),
                    ),
                )
            every { personRepository.hentÅrsakTilUtmelding(periodeId, ident) } returns null

            coEvery {
                meldekortregisterConnector.hentSisteFastsattMeldedato(
                    ident,
                    ÅrsakTilUtmelding.UTMELDT_I_ARBEIDSSØKERREGISTERET,
                    any(),
                )
            } returns null

            val korrelasjonsId = UUIDv7.newUuid()
            arbeidssøkerService.publiserAvsluttetArbeidssøkerperiode(person.ident, periodeId, korrelasjonsId)

            coVerify(exactly = 1) {
                meldekortregisterConnector.hentSisteFastsattMeldedato(
                    ident,
                    ÅrsakTilUtmelding.UTMELDT_I_ARBEIDSSØKERREGISTERET,
                    avregistrertTidspunkt.toLocalDate(),
                )
            }

            rapidsConnection.inspektør.message(0)["årsak"].asString() shouldBe
                ÅrsakTilUtmelding.UTMELDT_I_ARBEIDSSØKERREGISTERET.dbValue
            verify(exactly = 1) {
                personRepository.lagreÅrsakTilUtmelding(
                    periodeId,
                    ident,
                    ÅrsakTilUtmelding.UTMELDT_I_ARBEIDSSØKERREGISTERET,
                )
            }
            verify(exactly = 1) {
                meldingerRepository.lagreUtgåendeMelding(
                    korrelasjonsId,
                    ident,
                    match { melding ->
                        with(ObjectMapper().readTree(melding)) {
                            this["@event_name"].asString() == "avsluttet_arbeidssokerperiode" &&
                                this["ident"].asString() == ident &&
                                this["periodeId"].asString() == periodeId.toString() &&
                                this["avregistrertTidspunkt"].asLocalDateTime() == avregistrertTidspunkt &&
                                this["årsak"].asString() == ÅrsakTilUtmelding.UTMELDT_I_ARBEIDSSØKERREGISTERET.dbValue &&
                                !this.has("fastsattMeldedato")
                        }
                    },
                )
            }
        }
    }

    @Test
    fun `utelater fastsattMeldedato når ingen innsendte meldekort finnes`() {
        runBlocking {
            val person = person(ansvarligSystem = AnsvarligSystem.DP)
            every { personRepository.hentPerson(ident) } returns person
            coEvery { arbeidssøkerConnector.hentArbeidssøkerperioder(ident) } returns
                listOf(
                    ArbeidssøkerperiodeResponse(
                        periodeId = periodeId,
                        startet = startet.atZone(ZoneId.of("Europe/Oslo")).toOffsetDateTime(),
                        avsluttet = avregistrertTidspunkt.atZone(ZoneId.of("Europe/Oslo")).toOffsetDateTime(),
                        hendelser = emptyList(),
                    ),
                )
            every { personRepository.hentÅrsakTilUtmelding(periodeId, ident) } returns null
            coEvery {
                meldekortregisterConnector.hentSisteFastsattMeldedato(
                    ident,
                    ÅrsakTilUtmelding.UTMELDT_I_ARBEIDSSØKERREGISTERET,
                    any(),
                )
            } returns null

            val korrelasjonsId = UUIDv7.newUuid()
            arbeidssøkerService.publiserAvsluttetArbeidssøkerperiode(person.ident, periodeId, korrelasjonsId)

            coVerify(exactly = 1) {
                meldekortregisterConnector.hentSisteFastsattMeldedato(
                    ident,
                    ÅrsakTilUtmelding.UTMELDT_I_ARBEIDSSØKERREGISTERET,
                    avregistrertTidspunkt.toLocalDate(),
                )
            }

            rapidsConnection.inspektør.message(0).has("fastsattMeldedato") shouldBe false

            verify(exactly = 1) {
                meldingerRepository.lagreUtgåendeMelding(
                    korrelasjonsId,
                    ident,
                    match { melding ->
                        with(ObjectMapper().readTree(melding)) {
                            this["@event_name"].asString() == "avsluttet_arbeidssokerperiode" &&
                                this["ident"].asString() == ident &&
                                this["periodeId"].asString() == periodeId.toString() &&
                                this["avregistrertTidspunkt"].asLocalDateTime() == avregistrertTidspunkt &&
                                this["årsak"].asString() == ÅrsakTilUtmelding.UTMELDT_I_ARBEIDSSØKERREGISTERET.dbValue &&
                                !this.has("fastsattMeldedato")
                        }
                    },
                )
            }
        }
    }

    @Test
    fun `publiserer ikke melding når ansvarligSystem ikke er DP`() {
        runBlocking {
            val person = person(ansvarligSystem = AnsvarligSystem.ARENA)
            every { personRepository.hentPerson(ident) } returns person

            arbeidssøkerService.publiserAvsluttetArbeidssøkerperiode(
                person.ident,
                periodeId,
                UUIDv7.newUuid(),
            )

            rapidsConnection.inspektør.size shouldBe 0
            verify(exactly = 0) { meldingerRepository.lagreUtgåendeMelding(any(), any(), any()) }
        }
    }

    @Test
    fun `publiserer ikke melding når person ikke finnes og inkrementerer ikke metrikker`() {
        val metrikkFeilet = avsluttetArbeidssøkerperiodeMetrikker.avsluttetArbeidssøkerperiodeUtsendingFeilet.count()
        val metrikkSendt = avsluttetArbeidssøkerperiodeMetrikker.avsluttetArbeidssøkerperiodeSendt.count()

        runBlocking {
            every { personRepository.hentPerson(ident) } returns null

            arbeidssøkerService.publiserAvsluttetArbeidssøkerperiode(
                ident,
                periodeId,
                UUIDv7.newUuid(),
            )

            rapidsConnection.inspektør.size shouldBe 0
            avsluttetArbeidssøkerperiodeMetrikker.avsluttetArbeidssøkerperiodeUtsendingFeilet.count() shouldBe metrikkFeilet
            avsluttetArbeidssøkerperiodeMetrikker.avsluttetArbeidssøkerperiodeSendt.count() shouldBe metrikkSendt

            verify(exactly = 0) { meldingerRepository.lagreUtgåendeMelding(any(), any(), any()) }
        }
    }

    @Test
    fun `kaster exception hvis perioden ikke er avsluttet`() {
        runBlocking {
            val person = person(ansvarligSystem = AnsvarligSystem.DP)
            val aktivPeriode = avsluttetPeriode.copy(sluttTidspunkt = null)
            every { personRepository.hentPerson(ident) } returns person
            coEvery { arbeidssøkerConnector.hentArbeidssøkerperioder(ident) } returns
                listOf(
                    ArbeidssøkerperiodeResponse(
                        periodeId = aktivPeriode.periodeId,
                        startet = aktivPeriode.startTidspunkt.atZone(ZoneId.of("Europe/Oslo")).toOffsetDateTime(),
                        avsluttet = aktivPeriode.sluttTidspunkt?.atZone(ZoneId.of("Europe/Oslo"))?.toOffsetDateTime(),
                        hendelser = emptyList(),
                    ),
                )

            shouldThrow<IllegalArgumentException> {
                arbeidssøkerService.publiserAvsluttetArbeidssøkerperiode(
                    ident,
                    aktivPeriode.periodeId,
                    UUIDv7.newUuid(),
                )
            }

            rapidsConnection.inspektør.size shouldBe 0
            verify(exactly = 0) { meldingerRepository.lagreUtgåendeMelding(any(), any(), any()) }
        }
    }

    @Test
    fun `feiler stille og logger error når perioden ikke finnes`() {
        val logger = LoggerFactory.getLogger(ArbeidssøkerService::class.java) as Logger
        val listAppender = ListAppender<ILoggingEvent>()
        listAppender.start()
        logger.addAppender(listAppender)
        logger.level = Level.ERROR

        try {
            runBlocking {
                val person = person(ansvarligSystem = AnsvarligSystem.DP)
                every { personRepository.hentPerson(ident) } returns person
                coEvery { arbeidssøkerConnector.hentArbeidssøkerperioder(ident) } returns emptyList()

                shouldNotThrowAny {
                    arbeidssøkerService.publiserAvsluttetArbeidssøkerperiode(ident, periodeId, UUIDv7.newUuid())
                }

                rapidsConnection.inspektør.size shouldBe 0
                verify(exactly = 0) { meldingerRepository.lagreUtgåendeMelding(any(), any(), any()) }
                listAppender.list.any {
                    it.level == Level.ERROR &&
                        it.formattedMessage.contains("Fant ikke arbeidssøkerperiode med periodeId")
                } shouldBe true
            }
        } finally {
            logger.detachAppender(listAppender)
        }
    }

    @Test
    fun `kaster exception videre og publiserer ikke melding hvis meldekortregister feiler`() {
        runBlocking {
            val person = person(ansvarligSystem = AnsvarligSystem.DP)
            every { personRepository.hentPerson(ident) } returns person
            coEvery { arbeidssøkerConnector.hentArbeidssøkerperioder(ident) } returns
                listOf(
                    ArbeidssøkerperiodeResponse(
                        periodeId = periodeId,
                        startet = startet.atZone(ZoneId.of("Europe/Oslo")).toOffsetDateTime(),
                        avsluttet = avregistrertTidspunkt.atZone(ZoneId.of("Europe/Oslo")).toOffsetDateTime(),
                        hendelser = emptyList(),
                    ),
                )
            every { personRepository.hentÅrsakTilUtmelding(periodeId, ident) } returns null
            coEvery {
                meldekortregisterConnector.hentSisteFastsattMeldedato(
                    ident,
                    ÅrsakTilUtmelding.UTMELDT_I_ARBEIDSSØKERREGISTERET,
                    any(),
                )
            } throws RuntimeException("Meldekortregister utilgjengelig")

            shouldThrow<RuntimeException> {
                arbeidssøkerService.publiserAvsluttetArbeidssøkerperiode(
                    ident,
                    periodeId,
                    UUIDv7.newUuid(),
                )
            }

            rapidsConnection.inspektør.size shouldBe 0
            verify(exactly = 0) { meldingerRepository.lagreUtgåendeMelding(any(), any(), any()) }
        }
    }

    private val avsluttetPeriode =
        Arbeidssøkerperiode(
            periodeId = periodeId,
            ident = ident,
            startTidspunkt = startet,
            sluttTidspunkt = avregistrertTidspunkt,
            overtattBekreftelse = null,
        )

    private fun person(ansvarligSystem: AnsvarligSystem? = null) =
        Person(ident = ident).apply {
            setStatus(Status.DAGPENGERBRUKER)
            setAnsvarligSystem(ansvarligSystem)
        }
}
