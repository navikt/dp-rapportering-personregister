package no.nav.dagpenger.rapportering.personregister.mediator.tjenester

import ch.qos.logback.classic.Level
import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import com.github.navikt.tbd_libs.rapids_and_rivers.test_support.TestRapid
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import io.mockk.Called
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.runs
import io.mockk.verify
import no.nav.dagpenger.rapportering.personregister.mediator.FremtidigHendelseMediator
import no.nav.dagpenger.rapportering.personregister.mediator.PersonMediator
import no.nav.dagpenger.rapportering.personregister.mediator.db.MeldingerRepository
import no.nav.dagpenger.rapportering.personregister.mediator.db.PersonRepository
import no.nav.dagpenger.rapportering.personregister.mediator.utils.MetrikkerTestUtil.behandlingsresultatMetrikker
import no.nav.dagpenger.rapportering.personregister.mediator.utils.UUIDv7
import no.nav.dagpenger.rapportering.personregister.modell.hendelser.VedtakHendelse
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.slf4j.LoggerFactory
import tools.jackson.databind.ObjectMapper
import java.time.LocalDate
import java.time.LocalDate.now
import java.time.format.DateTimeFormatter.ISO_LOCAL_DATE

class BehandlingsresultatMottakTest {
    private val testRapid = TestRapid()
    private val personRepository = mockk<PersonRepository>(relaxed = true)
    private val personMediator = mockk<PersonMediator>(relaxed = true)
    private val fremtidigHendelseMediator = mockk<FremtidigHendelseMediator>(relaxed = true)
    private val meldingerRepository = mockk<MeldingerRepository>(relaxed = true)

    private val logger = LoggerFactory.getLogger(BehandlingsresultatMottak::class.java) as Logger
    private val sikkerlogg = LoggerFactory.getLogger("tjenestekall") as Logger
    private val loggAppender = ListAppender<ILoggingEvent>()
    private val sikkerloggAppender = ListAppender<ILoggingEvent>()

    init {
        BehandlingsresultatMottak(
            testRapid,
            personRepository,
            personMediator,
            fremtidigHendelseMediator,
            behandlingsresultatMetrikker,
            meldingerRepository,
        )
    }

    @BeforeEach
    fun setup() {
        testRapid.reset()
        loggAppender.start()
        sikkerloggAppender.start()
        logger.addAppender(loggAppender)
        sikkerlogg.addAppender(sikkerloggAppender)
    }

    @AfterEach
    fun tearDown() {
        logger.detachAppender(loggAppender)
        sikkerlogg.detachAppender(sikkerloggAppender)
    }

    @Test
    fun `onPacket behandler melding og inkrementerer metrikk`() {
        val metrikkCount = behandlingsresultatMetrikker.behandlingsresultatMottatt.count()
        val ident = "12345678903"
        val behandlingId = UUIDv7.newUuid().toString()
        val behandlingskjedeId = UUIDv7.newUuid().toString()
        val søknadId = UUIDv7.newUuid().toString()
        val fraOgMed1 = now().minusDays(10)
        val tilOgMed1 = now().minusDays(1)
        val fraOgMed2 = now().plusDays(1)

        val hendelser = mutableListOf<VedtakHendelse>()
        val fremtidigeHendelser = mutableListOf<VedtakHendelse>()
        every { personMediator.behandle(capture(hendelser), 1) } just runs
        every { fremtidigHendelseMediator.behandle(capture(fremtidigeHendelser)) } just runs

        val rettighetsperioder =
            """
            [
                {
                  "fraOgMed": "$fraOgMed1",
                  "tilOgMed": "$tilOgMed1",
                  "harRett": true,
                  "opprinnelse": "Ny"
                }, {
                  "fraOgMed": "$fraOgMed2",
                  "harRett": false,
                  "opprinnelse": "Ny"
                }
            ]
            """.trimIndent()
        val behandlingsresultat =
            """
            {
              "@event_name": "behandlingsresultat",
              "behandlingId": "$behandlingId",
              "behandlingskjedeId": "$behandlingskjedeId",
              "behandletHendelse": {
                "datatype": "string",
                "id": "$søknadId",
                "type": "Søknad"
              },
              "basertPå": "3fa85f64-5717-4562-b3fc-2c963f66afa6",
              "automatisk": true,
              "ident": "$ident",
              "opplysninger": [ ],
              "rettighetsperioder": $rettighetsperioder
            }
            """.trimIndent()

        testRapid.sendTestMessage(behandlingsresultat)

        verify { personRepository.slettFremtidigeVedtakHendelser(eq(ident), behandlingskjedeId) }
        sjekkLagretInnkommendeMelding(ident, behandlingId, behandlingskjedeId, rettighetsperioder)
        sjekkIngenLoggetSomIkkeBehandlet()

        hendelser.size shouldBe 1
        hendelser[0].ident shouldBe ident
        hendelser[0].motattTidspunkt.toLocalDate() shouldBe now()
        hendelser[0].startTidspunkt shouldBe fraOgMed1.atStartOfDay()
        hendelser[0].sluttTidspunkt shouldBe tilOgMed1.atStartOfDay()
        hendelser[0].referanseId shouldBe "$behandlingId-0"
        hendelser[0].utfall shouldBe true

        fremtidigeHendelser.size shouldBe 1
        fremtidigeHendelser[0].ident shouldBe ident
        fremtidigeHendelser[0].motattTidspunkt.toLocalDate() shouldBe now()
        fremtidigeHendelser[0].startTidspunkt shouldBe fraOgMed2.atStartOfDay()
        fremtidigeHendelser[0].sluttTidspunkt shouldBe null
        fremtidigeHendelser[0].referanseId shouldBe "FREMTIDIG-START-$behandlingId-1"
        fremtidigeHendelser[0].utfall shouldBe false

        behandlingsresultatMetrikker.behandlingsresultatMottatt.count() shouldBe metrikkCount + 1
    }

    @Test
    fun `skal hente søknadId fra behandletHendelse når type er Søknad`() {
        val ident = "12345678903"
        val behandlingId = UUIDv7.newUuid().toString()
        val behandlingskjedeId = UUIDv7.newUuid().toString()
        val søknadId = UUIDv7.newUuid().toString()
        val fraOgMed = now().minusDays(10)

        val hendelser = mutableListOf<VedtakHendelse>()
        every { personMediator.behandle(capture(hendelser), 1) } just runs

        val rettighetsperioder =
            """
            [
                {
                  "fraOgMed": "$fraOgMed",
                  "harRett": true,
                  "opprinnelse": "Ny"
                }
            ]
            """.trimIndent()
        val behandlingsresultat =
            """
            {
              "@event_name": "behandlingsresultat",
              "behandlingId": "$behandlingId",
              "behandlingskjedeId": "$behandlingskjedeId",
              "behandletHendelse": {
                "datatype": "string",
                "id": "$søknadId",
                "type": "Søknad"
              },
              "basertPå": "3fa85f64-5717-4562-b3fc-2c963f66afa6",
              "automatisk": true,
              "ident": "$ident",
              "opplysninger": [ ],
              "rettighetsperioder": $rettighetsperioder
            }
            """.trimIndent()

        testRapid.sendTestMessage(behandlingsresultat)

        verify { personRepository.slettFremtidigeVedtakHendelser(eq(ident), behandlingskjedeId) }
        sjekkLagretInnkommendeMelding(ident, behandlingId, behandlingskjedeId, rettighetsperioder)
        sjekkIngenLoggetSomIkkeBehandlet()

        hendelser.size shouldBe 1
        hendelser[0].ident shouldBe ident
        hendelser[0].motattTidspunkt.toLocalDate() shouldBe now()
        hendelser[0].startTidspunkt shouldBe fraOgMed.atStartOfDay()
        hendelser[0].sluttTidspunkt shouldBe null
        hendelser[0].referanseId shouldBe "$behandlingId-0"
        hendelser[0].utfall shouldBe true
    }

    @Test
    fun `onPacket kaster exception og inkrementerer metrikk hvis behandling av melding feiler`() {
        val metrikkCount = behandlingsresultatMetrikker.behandlingsresultatFeilet.count()
        every { personMediator.behandle(any<VedtakHendelse>()) } throws RuntimeException("kaboom")

        val exception =
            shouldThrow<RuntimeException> {
                testRapid.sendTestMessage(
                    """
                    {
                      "@event_name": "behandlingsresultat",
                      "behandlingId": "a9b1da30-ff3f-4484-9dad-235e620ca189",
                      "behandlingskjedeId": "7117556b-108f-48a9-ba3a-2880604a8fd3",
                      "behandletHendelse": {
                        "datatype": "string",
                        "id": "7117556b-108f-48a9-ba3a-2880604a8fd2",
                        "type": "Søknad"
                      },
                      "basertPå": "3fa85f64-5717-4562-b3fc-2c963f66afa6",
                      "automatisk": true,
                      "ident": "27298194126",
                      "opplysninger": [ ],
                      "rettighetsperioder": [
                        {
                          "fraOgMed": "2020-01-01",
                          "harRett": true,
                          "opprinnelse": "Ny"
                        }
                      ]
                    }
                    """.trimIndent(),
                )
            }

        exception.message shouldBe "kaboom"
        behandlingsresultatMetrikker.behandlingsresultatFeilet.count() shouldBe metrikkCount + 1
    }

    @Test
    fun `behandlingsresultat med regelverk Ferietillegg skal ikke behandles`() {
        val metrikkCount = behandlingsresultatMetrikker.behandlingsresultatMottatt.count()

        testRapid.sendTestMessage(
            """
            {
              "@event_name": "behandlingsresultat",
              "behandlingId": "a9b1da30-ff3f-4484-9dad-235e620ca189",
              "behandlingskjedeId": "7117556b-108f-48a9-ba3a-2880604a8fd3",
              "behandletHendelse": {
                "datatype": "string",
                "id": "7117556b-108f-48a9-ba3a-2880604a8fd2",
                "type": "Søknad"
              },
              "regelverk": "Ferietillegg",
              "basertPå": "3fa85f64-5717-4562-b3fc-2c963f66afa6",
              "automatisk": true,
              "ident": "27298194126",
              "opplysninger": [ ],
              "rettighetsperioder": [
                {
                  "fraOgMed": "2020-01-01",
                  "harRett": true,
                  "opprinnelse": "Ny"
                }
              ]
            }
            """.trimIndent(),
        )

        verify { personRepository wasNot Called }
        verify { personMediator wasNot Called }
        verify { fremtidigHendelseMediator wasNot Called }
        verify { meldingerRepository wasNot Called }
        behandlingsresultatMetrikker.behandlingsresultatMottatt.count() shouldBe metrikkCount
    }

    @Test
    fun `behandlingsresultat med regelverk som ikke er Ferietillegg skal behandles`() {
        val behandlingId = UUIDv7.newUuid().toString()
        val behandlingskjedeId = UUIDv7.newUuid().toString()
        val ident = "27298194126"
        val rettighetsperioder =
            """
            [
                {
                  "fraOgMed": "2020-01-01",
                  "harRett": true,
                  "opprinnelse": "Ny"
                }
            ]
            """.trimIndent()
        testRapid.sendTestMessage(
            """
            {
              "@event_name": "behandlingsresultat",
              "behandlingId": "$behandlingId",
              "behandlingskjedeId": "$behandlingskjedeId",
              "behandletHendelse": {
                "datatype": "string",
                "id": "7117556b-108f-48a9-ba3a-2880604a8fd2",
                "type": "Søknad"
              },
              "regelverk": "Annet regelverk",
              "basertPå": "3fa85f64-5717-4562-b3fc-2c963f66afa6",
              "automatisk": true,
              "ident": "$ident",
              "opplysninger": [ ],
              "rettighetsperioder": $rettighetsperioder
            }
            """.trimIndent(),
        )

        verify { personMediator.behandle(any<VedtakHendelse>()) }
        sjekkLagretInnkommendeMelding(ident, behandlingId, behandlingskjedeId, rettighetsperioder)
        sjekkIngenLoggetSomIkkeBehandlet()
    }

    @Test
    fun `behandlingsresultat med opprinnelse Arvet og fraOgMed i fortid skal ikke behandles`() {
        val behandlingId = UUIDv7.newUuid().toString()
        val behandlingskjedeId = UUIDv7.newUuid().toString()
        val ident = "27298194126"
        val rettighetsperioder =
            """
            [
                {
                  "fraOgMed": "${now().minusDays(14).format(ISO_LOCAL_DATE)}",
                  "harRett": true,
                  "opprinnelse": "Arvet"
                },
                {
                  "fraOgMed": "2020-02-02",
                  "harRett": true,
                  "opprinnelse": "Ny"
                }
            ]
            """.trimIndent()
        testRapid.sendTestMessage(
            """
            {
              "@event_name": "behandlingsresultat",
              "behandlingId": "$behandlingId",
              "behandlingskjedeId": "$behandlingskjedeId",
              "behandletHendelse": {
                "datatype": "string",
                "id": "7117556b-108f-48a9-ba3a-2880604a8fd2",
                "type": "Søknad"
              },
              "regelverk": "Annet regelverk",
              "basertPå": "3fa85f64-5717-4562-b3fc-2c963f66afa6",
              "automatisk": true,
              "ident": "$ident",
              "opplysninger": [ ],
              "rettighetsperioder": $rettighetsperioder
            }
            """.trimIndent(),
        )

        verify {
            fremtidigHendelseMediator wasNot Called
        }
        verify(exactly = 1) {
            personMediator.behandle(
                withArg<VedtakHendelse> { vedtakHendelse ->
                    vedtakHendelse.ident shouldBe ident
                    vedtakHendelse.startTidspunkt shouldBe LocalDate.of(2020, 2, 2).atStartOfDay()
                    vedtakHendelse.sluttTidspunkt shouldBe null
                    vedtakHendelse.referanseId shouldBe "$behandlingId-0"
                    vedtakHendelse.utfall shouldBe true
                },
            )
        }
        sjekkLagretInnkommendeMelding(ident, behandlingId, behandlingskjedeId, rettighetsperioder)
        sjekkLoggetSomIkkeBehandlet("fraOgMed=${now().minusDays(14)}, tilOgMed=null, harRett=true", ident)
    }

    @Test
    fun `behandlingsresultat med opprinnelse Arvet og fraOgMed i nåtid skal ikke behandles`() {
        val behandlingId = UUIDv7.newUuid().toString()
        val behandlingskjedeId = UUIDv7.newUuid().toString()
        val ident = "27298194126"
        val rettighetsperioder =
            """
            [
                {
                  "fraOgMed": "${now().format(ISO_LOCAL_DATE)}",
                  "harRett": true,
                  "opprinnelse": "Arvet"
                },
                {
                  "fraOgMed": "2020-02-02",
                  "harRett": true,
                  "opprinnelse": "Ny"
                }
            ]
            """.trimIndent()

        testRapid.sendTestMessage(
            """
            {
              "@event_name": "behandlingsresultat",
              "behandlingId": "$behandlingId",
              "behandlingskjedeId": "$behandlingskjedeId",
              "behandletHendelse": {
                "datatype": "string",
                "id": "7117556b-108f-48a9-ba3a-2880604a8fd2",
                "type": "Søknad"
              },
              "regelverk": "Annet regelverk",
              "basertPå": "3fa85f64-5717-4562-b3fc-2c963f66afa6",
              "automatisk": true,
              "ident": "$ident",
              "opplysninger": [ ],
              "rettighetsperioder": $rettighetsperioder
            }
            """.trimIndent(),
        )

        verify {
            fremtidigHendelseMediator wasNot Called
        }
        verify(exactly = 1) {
            personMediator.behandle(
                withArg<VedtakHendelse> { vedtakHendelse ->
                    vedtakHendelse.ident shouldBe ident
                    vedtakHendelse.startTidspunkt shouldBe LocalDate.of(2020, 2, 2).atStartOfDay()
                    vedtakHendelse.sluttTidspunkt shouldBe null
                    vedtakHendelse.referanseId shouldBe "$behandlingId-0"
                    vedtakHendelse.utfall shouldBe true
                },
            )
        }
        sjekkLagretInnkommendeMelding(ident, behandlingId, behandlingskjedeId, rettighetsperioder)
        sjekkLoggetSomIkkeBehandlet("fraOgMed=${now()}, tilOgMed=null, harRett=true", ident)
    }

    @Test
    fun `behandlingsresultat med opprinnelse Arvet og fraOgMed i fremtid skal behandles`() {
        val behandlingId = UUIDv7.newUuid().toString()
        val behandlingskjedeId = UUIDv7.newUuid().toString()
        val ident = "27298194126"
        val fremtidigFraOgMed = now().plusDays(10)
        val rettighetsperioder =
            """
            [
                {
                  "fraOgMed": "${fremtidigFraOgMed.format(ISO_LOCAL_DATE)}",
                  "harRett": true,
                  "opprinnelse": "Arvet"
                },
                {
                  "fraOgMed": "2020-02-02",
                  "harRett": true,
                  "opprinnelse": "Ny"
                }
            ]
            """.trimIndent()

        testRapid.sendTestMessage(
            """
            {
              "@event_name": "behandlingsresultat",
              "behandlingId": "$behandlingId",
              "behandlingskjedeId": "$behandlingskjedeId",
              "behandletHendelse": {
                "datatype": "string",
                "id": "7117556b-108f-48a9-ba3a-2880604a8fd2",
                "type": "Søknad"
              },
              "regelverk": "Annet regelverk",
              "basertPå": "3fa85f64-5717-4562-b3fc-2c963f66afa6",
              "automatisk": true,
              "ident": "$ident",
              "opplysninger": [ ],
              "rettighetsperioder": $rettighetsperioder
            }
            """.trimIndent(),
        )

        verify(exactly = 1) {
            personMediator.behandle(any<VedtakHendelse>())
        }
        verify(exactly = 1) {
            fremtidigHendelseMediator.behandle(any())
        }
        verify(exactly = 1) {
            fremtidigHendelseMediator.behandle(
                withArg<VedtakHendelse> { vedtakHendelse ->
                    vedtakHendelse.ident shouldBe ident
                    vedtakHendelse.startTidspunkt shouldBe fremtidigFraOgMed.atStartOfDay()
                    vedtakHendelse.sluttTidspunkt shouldBe null
                    vedtakHendelse.referanseId shouldBe "FREMTIDIG-START-$behandlingId-1"
                    vedtakHendelse.utfall shouldBe true
                },
            )
        }
        sjekkLagretInnkommendeMelding(ident, behandlingId, behandlingskjedeId, rettighetsperioder)
        sjekkIngenLoggetSomIkkeBehandlet()
    }

    @Test
    fun `behandlingsresultat med opprinnelse Arvet og tilOgMed i fremtid skal behandles`() {
        val behandlingId = UUIDv7.newUuid().toString()
        val behandlingskjedeId = UUIDv7.newUuid().toString()
        val ident = "27298194126"
        val fremtidigTilOgMed = now().plusDays(10)
        val rettighetsperioder =
            """
            [
                {
                  "fraOgMed": "2020-02-02",
                  "tilOgMed": "${fremtidigTilOgMed.format(ISO_LOCAL_DATE)}",
                  "harRett": true,
                  "opprinnelse": "Arvet"
                }
            ]
            """.trimIndent()

        testRapid.sendTestMessage(
            """
            {
              "@event_name": "behandlingsresultat",
              "behandlingId": "$behandlingId",
              "behandlingskjedeId": "$behandlingskjedeId",
              "behandletHendelse": {
                "datatype": "string",
                "id": "7117556b-108f-48a9-ba3a-2880604a8fd2",
                "type": "Søknad"
              },
              "regelverk": "Annet regelverk",
              "basertPå": "3fa85f64-5717-4562-b3fc-2c963f66afa6",
              "automatisk": true,
              "ident": "$ident",
              "opplysninger": [ ],
              "rettighetsperioder": $rettighetsperioder
            }
            """.trimIndent(),
        )

        verify { personMediator wasNot Called }
        verify(exactly = 1) {
            fremtidigHendelseMediator.behandle(any())
        }
        verify(exactly = 1) {
            fremtidigHendelseMediator.behandle(
                withArg<VedtakHendelse> { vedtakHendelse ->
                    vedtakHendelse.ident shouldBe ident
                    vedtakHendelse.startTidspunkt shouldBe LocalDate.of(2020, 2, 2).atStartOfDay()
                    vedtakHendelse.sluttTidspunkt shouldBe fremtidigTilOgMed.atStartOfDay()
                    vedtakHendelse.referanseId shouldBe "FREMTIDIG-STANS-$behandlingId-0"
                    vedtakHendelse.utfall shouldBe true
                },
            )
        }
        sjekkLagretInnkommendeMelding(ident, behandlingId, behandlingskjedeId, rettighetsperioder)
        sjekkIngenLoggetSomIkkeBehandlet()
    }

    @Test
    fun `behandlingsresultat med opprinnelse Arvet og tilOgMed i nåtid skal behandles som fremtidig hendelse`() {
        val behandlingId = UUIDv7.newUuid().toString()
        val behandlingskjedeId = UUIDv7.newUuid().toString()
        val ident = "27298194126"
        val rettighetsperioder =
            """
            [
                {
                  "fraOgMed": "2020-02-02",
                  "tilOgMed": "${now().format(ISO_LOCAL_DATE)}",
                  "harRett": true,
                  "opprinnelse": "Arvet"
                }
            ]
            """.trimIndent()

        testRapid.sendTestMessage(
            """
            {
              "@event_name": "behandlingsresultat",
              "behandlingId": "$behandlingId",
              "behandlingskjedeId": "$behandlingskjedeId",
              "behandletHendelse": {
                "datatype": "string",
                "id": "7117556b-108f-48a9-ba3a-2880604a8fd2",
                "type": "Søknad"
              },
              "regelverk": "Annet regelverk",
              "basertPå": "3fa85f64-5717-4562-b3fc-2c963f66afa6",
              "automatisk": true,
              "ident": "$ident",
              "opplysninger": [ ],
              "rettighetsperioder": $rettighetsperioder
            }
            """.trimIndent(),
        )

        verify {
            personMediator wasNot Called
        }
        verify(exactly = 1) {
            fremtidigHendelseMediator.behandle(
                withArg<VedtakHendelse> { vedtakHendelse ->
                    vedtakHendelse.ident shouldBe ident
                    vedtakHendelse.startTidspunkt shouldBe LocalDate.of(2020, 2, 2).atStartOfDay()
                    vedtakHendelse.sluttTidspunkt shouldBe now().atStartOfDay()
                    vedtakHendelse.referanseId shouldBe "FREMTIDIG-STANS-$behandlingId-0"
                    vedtakHendelse.utfall shouldBe true
                },
            )
        }
        sjekkLagretInnkommendeMelding(ident, behandlingId, behandlingskjedeId, rettighetsperioder)
        sjekkIngenLoggetSomIkkeBehandlet()
    }

    @Test
    fun `rettighetsperiode med fraOgMed i fortid og tilOgMed i fremtid skal behandles både nå og som fremtidig hendelse`() {
        val behandlingId = UUIDv7.newUuid().toString()
        val behandlingskjedeId = UUIDv7.newUuid().toString()
        val ident = "12345678903"
        val fraOgMed = now().minusDays(10)
        val tilOgMed = now().plusDays(30)
        val rettighetsperioder =
            """
            [
                {
                  "fraOgMed": "$fraOgMed",
                  "tilOgMed": "$tilOgMed",
                  "harRett": true,
                  "opprinnelse": "Ny"
                }
            ]
            """.trimIndent()

        val hendelser = mutableListOf<VedtakHendelse>()
        val fremtidigeHendelser = mutableListOf<VedtakHendelse>()
        every { personMediator.behandle(capture(hendelser)) } just runs
        every { fremtidigHendelseMediator.behandle(capture(fremtidigeHendelser)) } just runs

        testRapid.sendTestMessage(
            """
            {
              "@event_name": "behandlingsresultat",
              "behandlingId": "$behandlingId",
              "behandlingskjedeId": "$behandlingskjedeId",
              "behandletHendelse": { "datatype": "string", "id": "abc", "type": "Søknad" },
              "automatisk": true,
              "ident": "$ident",
              "opplysninger": [],
              "rettighetsperioder": $rettighetsperioder
            }
            """.trimIndent(),
        )

        hendelser.size shouldBe 1
        hendelser[0].referanseId shouldBe "$behandlingId-0"
        fremtidigeHendelser.size shouldBe 1
        fremtidigeHendelser[0].referanseId shouldBe "FREMTIDIG-STANS-$behandlingId-0"
        fremtidigeHendelser[0].startTidspunkt shouldBe fraOgMed.atStartOfDay()
        fremtidigeHendelser[0].sluttTidspunkt shouldBe tilOgMed.atStartOfDay()

        sjekkLagretInnkommendeMelding(ident, behandlingId, behandlingskjedeId, rettighetsperioder)
        sjekkIngenLoggetSomIkkeBehandlet()
    }

    @Test
    fun `rettighetsperiode med både fraOgMed og tilOgMed i fremtid skal gi to fremtidige hendelser`() {
        val behandlingId = UUIDv7.newUuid().toString()
        val behandlingskjedeId = UUIDv7.newUuid().toString()
        val ident = "12345678903"
        val fraOgMed = now().plusDays(5)
        val tilOgMed = now().plusDays(30)
        val rettighetsperioder =
            """
            [
                {
                  "fraOgMed": "$fraOgMed",
                  "tilOgMed": "$tilOgMed",
                  "harRett": true,
                  "opprinnelse": "Ny"
                }
            ]
            """.trimIndent()

        val hendelser = mutableListOf<VedtakHendelse>()
        val fremtidigeHendelser = mutableListOf<VedtakHendelse>()
        every { personMediator.behandle(capture(hendelser)) } just runs
        every { fremtidigHendelseMediator.behandle(capture(fremtidigeHendelser)) } just runs

        testRapid.sendTestMessage(
            """
            {
              "@event_name": "behandlingsresultat",
              "behandlingId": "$behandlingId",
              "behandlingskjedeId": "$behandlingskjedeId",
              "behandletHendelse": { "datatype": "string", "id": "abc", "type": "Søknad" },
              "automatisk": true,
              "ident": "$ident",
              "opplysninger": [],
              "rettighetsperioder": $rettighetsperioder
            }
            """.trimIndent(),
        )

        hendelser.size shouldBe 0
        fremtidigeHendelser.size shouldBe 2
        fremtidigeHendelser.any { it.referanseId == "FREMTIDIG-START-$behandlingId-0" } shouldBe true
        fremtidigeHendelser.any { it.referanseId == "FREMTIDIG-STANS-$behandlingId-0" } shouldBe true

        sjekkLagretInnkommendeMelding(ident, behandlingId, behandlingskjedeId, rettighetsperioder)
        sjekkIngenLoggetSomIkkeBehandlet()
    }

    @Test
    fun `rettighetsperiode med både fraOgMed og tilOgMed i nåtid skal både behandles nå og gi fremtidige hendelse`() {
        val behandlingId = UUIDv7.newUuid().toString()
        val behandlingskjedeId = UUIDv7.newUuid().toString()
        val ident = "12345678903"
        val fraOgMed = now()
        val tilOgMed = now()
        val rettighetsperioder =
            """
            [
                {
                  "fraOgMed": "$fraOgMed",
                  "tilOgMed": "$tilOgMed",
                  "harRett": true,
                  "opprinnelse": "Ny"
                }
            ]
            """.trimIndent()

        val hendelser = mutableListOf<VedtakHendelse>()
        val fremtidigeHendelser = mutableListOf<VedtakHendelse>()
        every { personMediator.behandle(capture(hendelser)) } just runs
        every { fremtidigHendelseMediator.behandle(capture(fremtidigeHendelser)) } just runs

        testRapid.sendTestMessage(
            """
            {
              "@event_name": "behandlingsresultat",
              "behandlingId": "$behandlingId",
              "behandlingskjedeId": "$behandlingskjedeId",
              "behandletHendelse": { "datatype": "string", "id": "abc", "type": "Søknad" },
              "automatisk": true,
              "ident": "$ident",
              "opplysninger": [],
              "rettighetsperioder": $rettighetsperioder
            }
            """.trimIndent(),
        )

        hendelser.size shouldBe 1
        hendelser[0].referanseId shouldBe "$behandlingId-0"
        fremtidigeHendelser.size shouldBe 1
        fremtidigeHendelser[0].referanseId shouldBe "FREMTIDIG-STANS-$behandlingId-0"

        sjekkLagretInnkommendeMelding(ident, behandlingId, behandlingskjedeId, rettighetsperioder)
        sjekkIngenLoggetSomIkkeBehandlet()
    }

    @Test
    fun `rettighetsperiode med både fraOgMed og tilOgMed i fortid skal behandles nå og ikke gi fremtidige hendelser`() {
        val behandlingId = UUIDv7.newUuid().toString()
        val behandlingskjedeId = UUIDv7.newUuid().toString()
        val ident = "12345678903"
        val fraOgMed = now().minusDays(30)
        val tilOgMed = now().minusDays(5)
        val rettighetsperioder =
            """
            [
                {
                  "fraOgMed": "$fraOgMed",
                  "tilOgMed": "$tilOgMed",
                  "harRett": true,
                  "opprinnelse": "Ny"
                }
            ]
            """.trimIndent()

        val hendelser = mutableListOf<VedtakHendelse>()
        val fremtidigeHendelser = mutableListOf<VedtakHendelse>()
        every { personMediator.behandle(capture(hendelser)) } just runs
        every { fremtidigHendelseMediator.behandle(capture(fremtidigeHendelser)) } just runs

        testRapid.sendTestMessage(
            """
            {
              "@event_name": "behandlingsresultat",
              "behandlingId": "$behandlingId",
              "behandlingskjedeId": "$behandlingskjedeId",
              "behandletHendelse": { "datatype": "string", "id": "abc", "type": "Søknad" },
              "automatisk": true,
              "ident": "$ident",
              "opplysninger": [],
              "rettighetsperioder": $rettighetsperioder
            }
            """.trimIndent(),
        )

        hendelser.size shouldBe 1
        hendelser[0].referanseId shouldBe "$behandlingId-0"
        fremtidigeHendelser.size shouldBe 0

        sjekkLagretInnkommendeMelding(ident, behandlingId, behandlingskjedeId, rettighetsperioder)
        sjekkIngenLoggetSomIkkeBehandlet()
    }

    @Test
    fun `rettighetsperiode med opprinnelse Arvet og både fraOgMed og tilOgMed i fortid skal ikke behandles og logges som warn`() {
        val behandlingId = UUIDv7.newUuid().toString()
        val behandlingskjedeId = UUIDv7.newUuid().toString()
        val ident = "12345678903"
        val fraOgMed = now().minusDays(30)
        val tilOgMed = now().minusDays(1)
        val rettighetsperioder =
            """
            [
                {
                  "fraOgMed": "$fraOgMed",
                  "tilOgMed": "$tilOgMed",
                  "harRett": false,
                  "opprinnelse": "Arvet"
                }
            ]
            """.trimIndent()

        testRapid.sendTestMessage(
            """
            {
              "@event_name": "behandlingsresultat",
              "behandlingId": "$behandlingId",
              "behandlingskjedeId": "$behandlingskjedeId",
              "behandletHendelse": { "datatype": "string", "id": "abc", "type": "Søknad" },
              "automatisk": true,
              "ident": "$ident",
              "opplysninger": [],
              "rettighetsperioder": $rettighetsperioder
            }
            """.trimIndent(),
        )

        verify { personMediator wasNot Called }
        verify { fremtidigHendelseMediator wasNot Called }
        sjekkLagretInnkommendeMelding(ident, behandlingId, behandlingskjedeId, rettighetsperioder)
        sjekkLoggetSomIkkeBehandlet("fraOgMed=$fraOgMed, tilOgMed=$tilOgMed, harRett=false", ident)
    }

    private fun ListAppender<ILoggingEvent>.ikkeBehandletMeldinger() =
        list
            .filter { it.level == Level.WARN && it.formattedMessage.startsWith("Rettighetsperiode behandles ikke") }
            .map { it.formattedMessage }

    private fun sjekkLoggetSomIkkeBehandlet(
        periode: String,
        ident: String,
    ) {
        // Ident skal kun logges i sikkerlogg
        loggAppender.ikkeBehandletMeldinger() shouldBe listOf("Rettighetsperiode behandles ikke: $periode")
        sikkerloggAppender.ikkeBehandletMeldinger() shouldBe listOf("Rettighetsperiode behandles ikke: $periode, ident=$ident")
    }

    private fun sjekkIngenLoggetSomIkkeBehandlet() {
        loggAppender.ikkeBehandletMeldinger() shouldBe emptyList()
        sikkerloggAppender.ikkeBehandletMeldinger() shouldBe emptyList()
    }

    private fun sjekkLagretInnkommendeMelding(
        ident: String,
        behandlingId: String,
        behandlingskjedeId: String,
        rettighetsperioder: String,
    ) {
        verify(exactly = 1) {
            meldingerRepository.lagreInnkommendeMelding(
                any(),
                ident,
                match { melding ->
                    with(ObjectMapper().readTree(melding)) {
                        this["@event_name"].asString() == "behandlingsresultat" &&
                            this["behandlingId"].asString() == behandlingId &&
                            this["behandlingskjedeId"].asString() == behandlingskjedeId &&
                            this["rettighetsperioder"].toString() == rettighetsperioder.replace("\n", "").replace(" ", "")
                    }
                },
            )
        }
    }
}
