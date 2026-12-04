package no.nav.dagpenger.rapportering.personregister.mediator.db

import io.github.oshai.kotlinlogging.KotlinLogging
import kotliquery.Row
import kotliquery.TransactionalSession
import kotliquery.queryOf
import kotliquery.sessionOf
import no.nav.dagpenger.rapportering.personregister.mediator.Configuration.defaultObjectMapper
import no.nav.dagpenger.rapportering.personregister.mediator.metrikker.ActionTimer
import no.nav.dagpenger.rapportering.personregister.mediator.utils.UUIDv7
import no.nav.dagpenger.rapportering.personregister.modell.AnsvarligSystem
import no.nav.dagpenger.rapportering.personregister.modell.Arbeidssøkerperiode
import no.nav.dagpenger.rapportering.personregister.modell.Kildesystem
import no.nav.dagpenger.rapportering.personregister.modell.Person
import no.nav.dagpenger.rapportering.personregister.modell.Status
import no.nav.dagpenger.rapportering.personregister.modell.TemporalCollection
import no.nav.dagpenger.rapportering.personregister.modell.hendelser.AnnenMeldegruppeHendelse
import no.nav.dagpenger.rapportering.personregister.modell.hendelser.AvsluttetArbeidssøkerperiodeHendelse
import no.nav.dagpenger.rapportering.personregister.modell.hendelser.DagpengerMeldegruppeHendelse
import no.nav.dagpenger.rapportering.personregister.modell.hendelser.Hendelse
import no.nav.dagpenger.rapportering.personregister.modell.hendelser.IkkeMeldtSegPå21DagerHendelse
import no.nav.dagpenger.rapportering.personregister.modell.hendelser.MeldepliktHendelse
import no.nav.dagpenger.rapportering.personregister.modell.hendelser.NødbremsHendelse
import no.nav.dagpenger.rapportering.personregister.modell.hendelser.PersonIkkeDagpengerSynkroniseringHendelse
import no.nav.dagpenger.rapportering.personregister.modell.hendelser.PersonSynkroniseringHendelse
import no.nav.dagpenger.rapportering.personregister.modell.hendelser.StartetArbeidssøkerperiodeHendelse
import no.nav.dagpenger.rapportering.personregister.modell.hendelser.SøknadHendelse
import no.nav.dagpenger.rapportering.personregister.modell.hendelser.VedtakFattetUtenforArenaHendelse
import no.nav.dagpenger.rapportering.personregister.modell.hendelser.VedtakHendelse
import org.postgresql.util.PGobject
import tools.jackson.module.kotlin.readValue
import java.time.LocalDate
import java.time.LocalDateTime
import java.util.UUID
import javax.sql.DataSource

class PersonRepositoryPostgres(
    private val dataSource: DataSource,
    private val actionTimer: ActionTimer,
) : PersonRepository {
    override fun hentPerson(ident: String): Person? =
        actionTimer.timedAction("db-hentPerson-gitt-ident") {
            sessionOf(dataSource).use { session ->
                session.transaction { tx ->
                    val personId = hentPersonId(ident) ?: return@transaction null
                    val statusHistorikk = hentStatusHistorikk(personId, tx)
                    val arbeidssøkerperioder = hentArbeidssøkerperioder(personId, ident, tx)
                    val versjon = hentVersjon(ident, tx) ?: return@transaction null

                    val vedtak = hentHarRettTilDp(ident, tx)
                    val meldeplikt = hentMeldeplikt(ident, tx)
                    val meldegruppe = hentMeldegruppe(ident, tx)
                    val ansvarligSystem = hentAnsvarligSystem(ident, tx)?.let { AnsvarligSystem.valueOf(it) }
                    val hendelser = hentHendelser(personId, ident, tx)

                    Person(
                        ident = ident,
                        statusHistorikk = statusHistorikk,
                        arbeidssøkerperioder = arbeidssøkerperioder.toMutableList(),
                        versjon = versjon,
                    ).apply {
                        setHarRettTilDp(vedtak)
                        setMeldeplikt(meldeplikt)
                        setMeldegruppe(meldegruppe)
                        setAnsvarligSystem(ansvarligSystem)
                        hendelser.forEach { this.hendelser.add(it) }
                    }
                }
            }
        }

    override fun hentPerson(personId: Long): Person? =
        actionTimer.timedAction("db-hentPerson-gitt-personId") {
            hentIdent(personId)?.let {
                hentPerson(it)
            } ?: run {
                logger.warn { "Fant ikke ident for personId=$personId" }
                null
            }
        }

    override fun finnesPerson(ident: String): Boolean =
        actionTimer.timedAction("db-finnesPerson") {
            sessionOf(dataSource).use { session ->
                session.run(
                    queryOf("SELECT EXISTS(SELECT 1 FROM personregister_person WHERE ident = :ident)", mapOf("ident" to ident))
                        .map { it.boolean(1) }
                        .asSingle,
                ) ?: false
            }
        }

    override fun lagrePerson(person: Person) =
        actionTimer.timedAction("db-lagrePerson") {
            sessionOf(dataSource).use { session ->
                session.transaction { tx ->
                    val personId =
                        tx.run(
                            queryOf(
                                """
                                INSERT INTO personregister_person (ident, status, meldeplikt, meldegruppe, versjon, ansvarlig_system, har_rett_til_dp) 
                                VALUES (:ident, :status, :meldeplikt, :meldegruppe, :versjon, :ansvarlig_system, :har_rett_til_dp) 
                                RETURNING id
                                """.trimIndent(),
                                mapOf(
                                    "ident" to person.ident,
                                    "status" to person.status.name,
                                    "meldeplikt" to person.meldeplikt,
                                    "meldegruppe" to person.meldegruppe,
                                    "versjon" to person.versjon,
                                    "ansvarlig_system" to person.ansvarligSystem?.name,
                                    "har_rett_til_dp" to person.harRettTilDp,
                                ),
                            ).map { row -> row.long("id") }
                                .asSingle,
                        ) ?: throw IllegalStateException("Klarte ikke å lagre person")

                    person.arbeidssøkerperioder.forEach { lagreArbeidssøkerperiode(personId, it, tx) }
                    person.hendelser.forEach { lagreHendelse(personId, it, tx) }
                    person.statusHistorikk
                        .getAll()
                        .forEach { (dato, status) ->
                            lagreStatusHistorikk(personId, dato, status, tx)
                        }
                }
            }
        }

    override fun oppdaterPerson(person: Person) =
        actionTimer.timedAction("db-oppdaterPerson") {
            sessionOf(dataSource).use { session ->
                session.transaction { tx ->
                    val personId = hentPersonId(person.ident) ?: throw IllegalStateException("Person finnes ikke")
                    val updateRows =
                        tx
                            .run(
                                queryOf(
                                    """
                                    UPDATE personregister_person 
                                    SET status = :status,
                                        meldeplikt = :meldeplikt,
                                        meldegruppe = :meldegruppe,
                                        versjon = :ny_versjon,
                                        ansvarlig_system = :ansvarlig_system,
                                        har_rett_til_dp = :har_rett_til_dp
                                    WHERE id = :id and versjon = :versjon
                                    """.trimIndent(),
                                    mapOf(
                                        "id" to personId,
                                        "status" to person.status.name,
                                        "meldeplikt" to person.meldeplikt,
                                        "meldegruppe" to person.meldegruppe,
                                        "versjon" to person.versjon,
                                        "ny_versjon" to person.versjon + 1,
                                        "ansvarlig_system" to person.ansvarligSystem?.name,
                                        "har_rett_til_dp" to person.harRettTilDp,
                                    ),
                                ).asUpdate,
                            )

                    if (updateRows == 0) {
                        throw OptimisticLockingException("Kunne ikke oppdatere person. Versjon: ${person.versjon}")
                    }

                    person.arbeidssøkerperioder.forEach { lagreArbeidssøkerperiode(personId, it, tx) }
                    person.hendelser.forEach { lagreHendelse(personId, it, tx) }
                    person.statusHistorikk
                        .getAll()
                        .forEach { (dato, status) ->
                            lagreStatusHistorikk(personId, dato, status, tx)
                        }
                }
            }
        }

    override fun oppdaterIdent(
        person: Person,
        nyIdent: String,
    ) = actionTimer.timedAction("db-oppdaterIdent") {
        sessionOf(dataSource).use { session ->
            session.transaction { tx ->
                tx.run(
                    queryOf(
                        "UPDATE fremtidig_hendelse SET ident = :nyIdent WHERE ident = :ident",
                        mapOf(
                            "ident" to person.ident,
                            "nyIdent" to nyIdent,
                        ),
                    ).asUpdate,
                )
                tx
                    .run(
                        queryOf(
                            "UPDATE personregister_person SET ident = :nyIdent WHERE ident = :ident",
                            mapOf(
                                "ident" to person.ident,
                                "nyIdent" to nyIdent,
                            ),
                        ).asUpdate,
                    ).validateRowsAffected()
            }
        }
    }

    override fun hentAntallPersoner(): Int =
        actionTimer.timedAction("db-hentAntallPersoner") {
            sessionOf(dataSource).use { session ->
                session.run(
                    queryOf("SELECT COUNT(*) FROM personregister_person")
                        .map { it.int(1) }
                        .asSingle,
                ) ?: 0
            }
        }

    override fun hentAntallHendelser(): Int =
        actionTimer.timedAction("db-hentAntallHendelser") {
            sessionOf(dataSource).use { session ->
                session.run(
                    queryOf("SELECT COUNT(*) FROM personregister_hendelse")
                        .map { it.int(1) }
                        .asSingle,
                ) ?: 0
            }
        }

    override fun hentAntallFremtidigeHendelser(): Int =
        actionTimer.timedAction("db-hentAntallFremtidigeHendelser") {
            sessionOf(dataSource).use { session ->
                session.run(
                    queryOf("SELECT COUNT(*) FROM fremtidig_hendelse")
                        .map { it.int(1) }
                        .asSingle,
                ) ?: 0
            }
        }

    override fun hentAntallDagpengebrukere(): Int =
        actionTimer.timedAction("db-hentAntallDagpengebrukere") {
            sessionOf(dataSource).use { session ->
                session.run(
                    queryOf("SELECT COUNT(*) FROM personregister_person WHERE status = 'DAGPENGERBRUKER'")
                        .map { it.int(1) }
                        .asSingle,
                ) ?: 0
            }
        }

    override fun hentAntallOvetagelser(): Int =
        actionTimer.timedAction("db-hentAntallOvertagelser") {
            sessionOf(dataSource).use { session ->
                session.run(
                    queryOf("SELECT COUNT(*) FROM arbeidssoker WHERE overtatt_bekreftelse = true")
                        .map { it.int(1) }
                        .asSingle,
                ) ?: 0
            }
        }

    override fun lagreFremtidigHendelse(hendelse: Hendelse) =
        actionTimer.timedAction("db-lagreFremtidigHendelse") {
            sessionOf(dataSource)
                .use { session ->
                    session.transaction { tx ->
                        tx.run(
                            queryOf(
                                """
                INSERT INTO fremtidig_hendelse (korrelasjons_id, ident, dato, start_dato, slutt_dato, kilde,referanse_id, type, extra) 
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?::jsonb)
                ON CONFLICT (referanse_id) 
                DO UPDATE SET 
                    korrelasjons_id = EXCLUDED.korrelasjons_id,
                    ident = EXCLUDED.ident,
                    dato = EXCLUDED.dato,
                    start_dato = EXCLUDED.start_dato,
                    slutt_dato = EXCLUDED.slutt_dato,
                    kilde = EXCLUDED.kilde,
                    type = EXCLUDED.type,
                    extra = EXCLUDED.extra
                """,
                                hendelse.korrelasjonsId,
                                hendelse.ident,
                                hendelse.motattTidspunkt,
                                hendelse.startTidspunkt,
                                hendelse.sluttTidspunkt,
                                hendelse.kilde.name,
                                hendelse.referanseId,
                                hendelse::class.simpleName,
                                hendelse.hentEkstrafelter(),
                            ).asUpdate,
                        )
                    }
                }.validateRowsAffected()
        }

    override fun hentHendelserSomSkalAktiveres(): List<Hendelse> =
        actionTimer.timedAction("db-hentHendelserSomSkalAktiveres") {
            sessionOf(dataSource).use { session ->
                session.run(
                    queryOf(
                        """
                        SELECT *
                        FROM fremtidig_hendelse
                        WHERE (DATE(start_dato) <= current_date AND NOT referanse_id LIKE 'FREMTIDIG-STANS%')
                            OR (
                                type = 'VedtakHendelse'
                                AND DATE(slutt_dato) < current_date
                                AND referanse_id LIKE 'FREMTIDIG-STANS%'
                            )
                        ORDER BY
                            ident,
                            CASE
                                WHEN type = 'VedtakHendelse' AND referanse_id LIKE 'FREMTIDIG-STANS%' THEN slutt_dato
                                ELSE start_dato
                            END,
                            -- Hendelser basert på sluttdato skal komme før hendelser basert på startdato
                            CASE
                                WHEN type = 'VedtakHendelse' AND referanse_id LIKE 'FREMTIDIG-STANS%' THEN 0
                                ELSE 1
                            END,
                            referanse_id
                        """.trimIndent(),
                    ).map { tilHendelse(it, it.string("ident")) }
                        .asList,
                )
            }
        }

    override fun slettFremtidigHendelse(referanseId: String) =
        actionTimer.timedAction("db-slettFremtidigHendelse") {
            sessionOf(dataSource)
                .use { session ->
                    session.transaction { tx ->
                        tx.run(
                            queryOf(
                                "DELETE FROM fremtidig_hendelse WHERE referanse_id = :referanse_id",
                                mapOf(
                                    "referanse_id" to referanseId,
                                ),
                            ).asUpdate,
                        )
                    }
                }.validateRowsAffected()
        }

    override fun slettFremtidigeArenaHendelser(ident: String): Int =
        actionTimer.timedAction("db-slettFremtidigeArenaHendelser") {
            sessionOf(dataSource).use { session ->
                session.transaction { tx ->
                    tx.run(
                        queryOf(
                            "DELETE FROM fremtidig_hendelse WHERE kilde = 'Arena' AND ident = :ident",
                            mapOf(
                                "ident" to ident,
                            ),
                        ).asUpdate,
                    )
                }
            }
        }

    override fun slettFremtidigeVedtakHendelser(
        ident: String,
        behandlingskjedeId: String,
    ): Int =
        actionTimer.timedAction("db-slettFremtidigeVedtakHendelser") {
            sessionOf(dataSource).use { session ->
                session.transaction { tx ->
                    tx.run(
                        queryOf(
                            """
                            DELETE FROM fremtidig_hendelse
                            WHERE type = 'VedtakHendelse'
                              AND ident = :ident
                              AND (
                                extra @> jsonb_build_object('behandlingskjedeId', :behandlingskjede_id::text)
                                OR extra ->> 'behandlingskjedeId' IS NULL
                              )
                            """.trimIndent(),
                            mapOf(
                                "ident" to ident,
                                "behandlingskjede_id" to behandlingskjedeId,
                            ),
                        ).asUpdate,
                    )
                }
            }
        }

    override fun hentPersonerMedDagpenger(): List<String> =
        sessionOf(dataSource).use { session ->
            session.run(
                queryOf(
                    """
                    SELECT ident FROM personregister_person p 
                    INNER JOIN arbeidssoker arbs on p.id = arbs.person_id 
                    WHERE p.status = 'DAGPENGERBRUKER' AND arbs.overtatt_bekreftelse IS NOT true AND arbs.avsluttet IS null
                    """.trimIndent(),
                ).map { it.string("ident") }
                    .asList,
            )
        }

    override fun hentPersonerMedDagpengerOgAktivPerioode(): List<String> =
        sessionOf(dataSource).use { session ->
            session.run(
                queryOf(
                    """
                    SELECT ident FROM personregister_person p 
                    INNER JOIN arbeidssoker arbs on p.id = arbs.person_id 
                    WHERE p.status = 'DAGPENGERBRUKER' AND arbs.avsluttet IS null
                    """.trimIndent(),
                ).map { it.string("ident") }
                    .asList,
            )
        }

    override fun hentPersonerMedDagpengerUtenArbeidssokerperiode(): List<String> =
        sessionOf(dataSource).use { session ->
            session.run(
                queryOf(
                    """
                    SELECT p.ident
                    FROM personregister_person p
                    LEFT JOIN arbeidssoker arbs ON p.id = arbs.person_id
                    WHERE p.status = 'DAGPENGERBRUKER' AND arbs.person_id IS NULL;
                    """.trimIndent(),
                ).map { it.string("ident") }
                    .asList,
            )
        }

    override fun hentPersonerSomKanSlettes(): List<String> =
        sessionOf(dataSource).use { session ->
            session.run(
                queryOf(
                    """
                    SELECT ident FROM personregister_person p 
                    WHERE p.status = 'IKKE_DAGPENGERBRUKER'
                    AND (SELECT count(*) FROM personregister_hendelse h WHERE h.person_id = p.id AND h.dato > CURRENT_DATE - INTERVAL '60 days') = 0
                    AND (
                        SELECT count(*)
                        FROM fremtidig_hendelse fh
                        WHERE fh.ident = p.ident
                            AND NOT (fh.extra @> '{"statusMeldeplikt": false}'::jsonb)
                            AND NOT (fh.extra @> '{"meldegruppeKode": "ARBS"}'::jsonb)
                    ) = 0
                    """.trimIndent(),
                ).map { it.string("ident") }
                    .asList,
            )
        }

    override fun slettPerson(ident: String) =
        actionTimer.timedAction("db-slettPerson") {
            sessionOf(dataSource)
                .use { session ->
                    session.transaction { tx ->
                        val personId = hentPersonId(ident)
                        tx.run(
                            queryOf(
                                "DELETE FROM fremtidig_hendelse WHERE ident = :ident",
                                mapOf(
                                    "ident" to ident,
                                ),
                            ).asUpdate,
                        )
                        tx.run(
                            queryOf(
                                "DELETE FROM status_historikk WHERE person_id = :person_id",
                                mapOf(
                                    "person_id" to personId,
                                ),
                            ).asUpdate,
                        )
                        tx.run(
                            queryOf(
                                "DELETE FROM personregister_hendelse WHERE person_id = :person_id",
                                mapOf(
                                    "person_id" to personId,
                                ),
                            ).asUpdate,
                        )
                        tx.run(
                            queryOf(
                                "DELETE FROM arbeidssoker WHERE person_id = :person_id",
                                mapOf(
                                    "person_id" to personId,
                                ),
                            ).asUpdate,
                        )
                        tx.run(
                            queryOf(
                                "DELETE FROM arbeidssoker_beslutning WHERE person_id = :person_id",
                                mapOf(
                                    "person_id" to personId,
                                ),
                            ).asUpdate,
                        )
                        tx.run(
                            queryOf(
                                "DELETE FROM personregister_person WHERE ident = :ident",
                                mapOf(
                                    "ident" to ident,
                                ),
                            ).asUpdate,
                        )
                    }
                }.validateRowsAffected()
        }

    override fun hentPersonMedPeriodeId(periodeId: UUID): Person? {
        val ident =
            try {
                sessionOf(dataSource).use { session ->
                    session.run(
                        queryOf(
                            """
                            SELECT pers.ident FROM arbeidssoker arbs 
                            INNER JOIN personregister_person pers ON arbs.person_id = pers.id
                            WHERE arbs.periode_id = :periode_id
                            """.trimIndent(),
                            mapOf("periode_id" to periodeId),
                        ).map { row -> row.string("ident") }
                            .asSingle,
                    )
                }
            } catch (e: Exception) {
                logger.error(e) { "Feil ved henting av person i query med periodeId $periodeId" }
                return null
            }

        if (ident == null) {
            logger.error { "Fant ikke person med periodeId $periodeId" }
            return null
        } else {
            return hentPerson(ident)
        }
    }

    override fun hentPersonerMedDagpengerMedAvvikBekreftelse() =
        sessionOf(dataSource).use { session ->
            session.run(
                queryOf(
                    """
                    SELECT ident FROM personregister_person p
                    INNER JOIN arbeidssoker arbs on p.id = arbs.person_id
                    WHERE p.status = 'DAGPENGERBRUKER'
                    AND arbs.avsluttet is null and  arbs.overtatt_bekreftelse IS not true
                    """.trimIndent(),
                ).map { it.string("ident") }
                    .asList,
            )
        }

    override fun hentPersonerUtenDagpengerMedAvvikBekreftelse() =
        sessionOf(dataSource).use { session ->
            session.run(
                queryOf(
                    """
                    SELECT ident FROM personregister_person p
                    INNER JOIN arbeidssoker arbs on p.id = arbs.person_id
                    WHERE p.status = 'IKKE_DAGPENGERBRUKER'
                    AND arbs.avsluttet is null and  arbs.overtatt_bekreftelse IS not false
                    """.trimIndent(),
                ).map { it.string("ident") }
                    .asList,
            )
        }

    override fun hentAlleIdenter(): List<String> =
        sessionOf(dataSource).use { session ->
            session.run(
                queryOf("SELECT ident FROM personregister_person")
                    .map { it.string("ident") }
                    .asList,
            )
        }

    override fun hentIdenterMedAvvik(): List<String> =
        sessionOf(dataSource).use { session ->
            session.run(
                queryOf(
                    """
                    SELECT ident from personregister_person  p where p.status = 'IKKE_DAGPENGERBRUKER' and p.meldeplikt = false and p.meldegruppe = 'DAGP';
                    """.trimIndent(),
                ).map { it.string("ident") }
                    .asList,
            )
        }

    override fun hentPersonId(ident: String): Long? =
        sessionOf(dataSource).use { session ->
            session.run(
                queryOf("SELECT id FROM personregister_person WHERE ident = :ident", mapOf("ident" to ident))
                    .map { row -> row.long("id") }
                    .asSingle,
            )
        }

    override fun hentIdent(personId: Long): String? =
        sessionOf(dataSource).use { session ->
            session.run(
                queryOf("SELECT ident FROM personregister_person WHERE id = :id", mapOf("id" to personId))
                    .map { row -> row.string("ident") }
                    .asSingle,
            )
        }

    override fun lagreÅrsakTilUtmelding(
        periodeId: UUID,
        ident: String,
        årsak: Arbeidssøkerperiode.ÅrsakTilUtmelding,
    ) {
        sessionOf(dataSource).use { session ->
            session.run(
                queryOf(
                    """
                    UPDATE arbeidssoker 
                    SET aarsak_til_utmelding = :aarsak, sist_endret = :sist_endret
                    WHERE periode_id = :periode_id 
                    AND person_id = (SELECT id FROM personregister_person WHERE ident = :ident)
                    """.trimIndent(),
                    mapOf(
                        "aarsak" to årsak.dbValue,
                        "sist_endret" to LocalDateTime.now(),
                        "periode_id" to periodeId,
                        "ident" to ident,
                    ),
                ).asUpdate,
            )
        }
    }

    override fun hentUtmeldinginfo(
        periodeId: UUID,
        ident: String,
    ): ArbeidssøkerperiodeUtmeldingInfo? =
        sessionOf(dataSource).use { session ->
            session.run(
                queryOf(
                    """
                    SELECT aarsak_til_utmelding, avsluttet, sist_endret
                    FROM arbeidssoker
                    WHERE periode_id = :periode_id
                    AND person_id = (SELECT id FROM personregister_person WHERE ident = :ident)
                    """.trimIndent(),
                    mapOf(
                        "periode_id" to periodeId,
                        "ident" to ident,
                    ),
                ).map { row ->
                    val årsak =
                        row
                            .stringOrNull("aarsak_til_utmelding")
                            ?.let { Arbeidssøkerperiode.ÅrsakTilUtmelding.fromDbValue(it) }

                    if (årsak != null) {
                        ArbeidssøkerperiodeUtmeldingInfo(
                            årsakTilUtmelding = årsak,
                            datoForUtmelding = row.localDateOrNull("avsluttet") ?: row.localDate("sist_endret"),
                        )
                    } else {
                        null
                    }
                }.asSingle,
            )
        }

    private fun hentVersjon(
        ident: String,
        tx: TransactionalSession,
    ): Int? =
        tx.run(
            queryOf("SELECT versjon FROM personregister_person WHERE ident = :ident", mapOf("ident" to ident))
                .map { row -> row.int("versjon") }
                .asSingle,
        )

    private fun lagreHendelse(
        personId: Long,
        hendelse: Hendelse,
        tx: TransactionalSession,
    ) = actionTimer.timedAction("db-lagreHendelse") {
        tx.run(
            queryOf(
                // language=PostgreSQL
                """
                INSERT INTO personregister_hendelse (korrelasjons_id, person_id, dato, start_dato, slutt_dato, kilde, referanse_id, type, extra) 
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?::jsonb)
                ON CONFLICT (referanse_id) 
                DO UPDATE SET 
                    korrelasjons_id = EXCLUDED.korrelasjons_id,
                    person_id = EXCLUDED.person_id,
                    dato = EXCLUDED.dato,
                    start_dato = EXCLUDED.start_dato,
                    slutt_dato = EXCLUDED.slutt_dato,
                    kilde = EXCLUDED.kilde,
                    type = EXCLUDED.type,
                    extra = EXCLUDED.extra
                """,
                hendelse.korrelasjonsId,
                personId,
                hendelse.motattTidspunkt,
                hendelse.startTidspunkt.tilPostgresqlTimestamp(),
                hendelse.sluttTidspunkt?.tilPostgresqlTimestamp(),
                hendelse.kilde.name,
                hendelse.referanseId,
                hendelse::class.simpleName,
                hendelse.hentEkstrafelter(),
            ).asUpdate,
        )
    }

    private fun Hendelse.hentEkstrafelter(): String? =
        when (this) {
            is DagpengerMeldegruppeHendelse -> {
                defaultObjectMapper.writeValueAsString(
                    MeldegruppeExtra(meldegruppeKode = this.meldegruppeKode, harMeldtSeg = this.harMeldtSeg),
                )
            }

            is AnnenMeldegruppeHendelse -> {
                defaultObjectMapper.writeValueAsString(
                    MeldegruppeExtra(meldegruppeKode = this.meldegruppeKode, harMeldtSeg = this.harMeldtSeg),
                )
            }

            is MeldepliktHendelse -> {
                defaultObjectMapper.writeValueAsString(
                    MeldepliktExtra(statusMeldeplikt = this.statusMeldeplikt, harMeldtSeg = this.harMeldtSeg),
                )
            }

            is VedtakHendelse -> {
                defaultObjectMapper.writeValueAsString(
                    VedtakExtra(utfall = this.utfall, behandlingskjedeId = behandlingskjedeId),
                )
            }

            is VedtakFattetUtenforArenaHendelse -> {
                defaultObjectMapper.writeValueAsString(
                    VedtakFattetUtenforArenaExtra(
                        behandlingId = this.behandlingId,
                        søknadId = this.søknadId,
                        sakId = this.sakId,
                    ),
                )
            }

            else -> {
                null
            }
        }

    private fun hentHarRettTilDp(
        ident: String,
        tx: TransactionalSession,
    ): Boolean =
        tx
            .run(
                queryOf("SELECT har_rett_til_dp FROM personregister_person WHERE ident = :ident", mapOf("ident" to ident))
                    .map { row -> row.boolean("har_rett_til_dp") }
                    .asSingle,
            ) ?: throw IllegalStateException("Klarte ikke å hente vedtak")

    private fun hentMeldegruppe(
        ident: String,
        tx: TransactionalSession,
    ): String? =
        tx.run(
            queryOf("SELECT meldegruppe FROM personregister_person WHERE ident = :ident", mapOf("ident" to ident))
                .map { row -> row.stringOrNull("meldegruppe") }
                .asSingle,
        )

    private fun hentMeldeplikt(
        ident: String,
        tx: TransactionalSession,
    ): Boolean =
        tx.run(
            queryOf("SELECT meldeplikt FROM personregister_person WHERE ident = :ident", mapOf("ident" to ident))
                .map { row -> row.boolean("meldeplikt") }
                .asSingle,
        ) ?: throw IllegalStateException("Klarte ikke å hente meldeplikt")

    private fun hentHendelser(
        personId: Long,
        ident: String,
        tx: TransactionalSession,
    ): List<Hendelse> =
        tx.run(
            queryOf("SELECT * FROM personregister_hendelse WHERE person_id = :person_id", mapOf("person_id" to personId))
                .map { tilHendelse(it, ident) }
                .asList,
        )

    private fun tilHendelse(
        row: Row,
        ident: String,
    ): Hendelse {
        val korrelasjonsId = UUIDv7.fromString(row.string("korrelasjons_id"))
        val type = row.string("type")
        val motattTidspunkt = row.localDateTime("dato")
        val startTidspunkt = row.fraPostgresqlTimestamp("start_dato")
        val sluttTidspunkt = row.fraPostgresqlTimestamp("slutt_dato")
        val referanseId = row.string("referanse_id")
        val extra = row.stringOrNull("extra")
        val kilde = row.string("kilde")

        return when (type) {
            "SøknadHendelse" -> {
                SøknadHendelse(
                    korrelasjonsId = korrelasjonsId,
                    ident = ident,
                    motattTidspunkt = motattTidspunkt,
                    startTidspunkt = startTidspunkt ?: motattTidspunkt,
                    referanseId = referanseId,
                )
            }

            "DagpengerMeldegruppeHendelse" -> {
                val meldegruppeExtra = defaultObjectMapper.readValue<MeldegruppeExtra>(extra!!)
                DagpengerMeldegruppeHendelse(
                    korrelasjonsId = korrelasjonsId,
                    ident = ident,
                    motattTidspunkt = motattTidspunkt,
                    referanseId = referanseId,
                    startTidspunkt =
                        startTidspunkt ?: throw IllegalStateException(
                            "DagpengerMeldegruppeHendelse med referanseId $referanseId mangler startTidspunkt",
                        ),
                    sluttTidspunkt = sluttTidspunkt,
                    meldegruppeKode = meldegruppeExtra.meldegruppeKode,
                    harMeldtSeg = meldegruppeExtra.harMeldtSeg ?: true,
                    kilde = Kildesystem.valueOf(kilde),
                )
            }

            "AnnenMeldegruppeHendelse" -> {
                val meldegruppeExtra = defaultObjectMapper.readValue<MeldegruppeExtra>(extra!!)
                AnnenMeldegruppeHendelse(
                    korrelasjonsId = korrelasjonsId,
                    ident = ident,
                    motattTidspunkt = motattTidspunkt,
                    referanseId = referanseId,
                    startTidspunkt =
                        startTidspunkt ?: throw IllegalStateException(
                            "AnnenMeldegruppeHendelse med referanseId $referanseId mangler startTidspunkt",
                        ),
                    sluttTidspunkt = sluttTidspunkt,
                    meldegruppeKode = meldegruppeExtra.meldegruppeKode,
                    harMeldtSeg = meldegruppeExtra.harMeldtSeg ?: true,
                )
            }

            "MeldepliktHendelse" -> {
                val meldepliktExtra = defaultObjectMapper.readValue<MeldepliktExtra>(extra!!)
                MeldepliktHendelse(
                    korrelasjonsId = korrelasjonsId,
                    ident = ident,
                    motattTidspunkt = motattTidspunkt,
                    referanseId = referanseId,
                    startTidspunkt =
                        startTidspunkt ?: throw IllegalStateException(
                            "MeldepliktHendelse med referanseId $referanseId mangler startTidspunkt",
                        ),
                    sluttTidspunkt = sluttTidspunkt,
                    statusMeldeplikt = meldepliktExtra.statusMeldeplikt,
                    kilde = Kildesystem.valueOf(kilde),
                    harMeldtSeg = meldepliktExtra.harMeldtSeg ?: true,
                )
            }

            "IkkeMeldtSegPå21DagerHendelse" -> {
                IkkeMeldtSegPå21DagerHendelse(
                    korrelasjonsId = korrelasjonsId,
                    ident = ident,
                    motattTidspunkt = motattTidspunkt,
                    startTidspunkt = motattTidspunkt,
                    referanseId = referanseId,
                )
            }

            "StartetArbeidssøkerperiodeHendelse" -> {
                StartetArbeidssøkerperiodeHendelse(
                    korrelasjonsId = korrelasjonsId,
                    periodeId = UUIDv7.fromString(referanseId),
                    ident = ident,
                    motattTidspunkt = motattTidspunkt,
                    startTidspunkt =
                        startTidspunkt ?: throw IllegalStateException(
                            "StartetArbeidssøkerperiodeHendelse med referanseId $referanseId mangler startTidspunkt",
                        ),
                )
            }

            "AvsluttetArbeidssøkerperiodeHendelse" -> {
                AvsluttetArbeidssøkerperiodeHendelse(
                    korrelasjonsId = korrelasjonsId,
                    periodeId = UUIDv7.fromString(referanseId),
                    ident = ident,
                    motattTidspunkt = motattTidspunkt,
                    startTidspunkt =
                        startTidspunkt ?: throw IllegalStateException(
                            "AvsluttetArbeidssøkerperiodeHendelse med referanseId $referanseId mangler startTidspunkt",
                        ),
                    sluttTidspunkt =
                        sluttTidspunkt ?: throw IllegalStateException(
                            "AvsluttetArbeidssøkerperiodeHendelse med referanseId $referanseId mangler sluttTidspunkt",
                        ),
                )
            }

            "PersonSynkroniseringHendelse" -> {
                PersonSynkroniseringHendelse(
                    korrelasjonsId = korrelasjonsId,
                    ident = ident,
                    motattTidspunkt = motattTidspunkt,
                    referanseId = referanseId,
                    startTidspunkt = motattTidspunkt,
                )
            }

            "PersonIkkeDagpengerSynkroniseringHendelse" -> {
                PersonIkkeDagpengerSynkroniseringHendelse(
                    korrelasjonsId = korrelasjonsId,
                    ident = ident,
                    motattTidspunkt = motattTidspunkt,
                    referanseId = referanseId,
                    startTidspunkt = motattTidspunkt,
                )
            }

            "VedtakHendelse" -> {
                val vedtakExtra = defaultObjectMapper.readValue<VedtakExtra>(extra!!)

                VedtakHendelse(
                    korrelasjonsId = korrelasjonsId,
                    ident = ident,
                    motattTidspunkt = motattTidspunkt,
                    startTidspunkt = startTidspunkt ?: motattTidspunkt,
                    sluttTidspunkt = sluttTidspunkt,
                    referanseId = referanseId,
                    utfall = vedtakExtra.utfall,
                    behandlingskjedeId = vedtakExtra.behandlingskjedeId,
                )
            }

            "VedtakFattetUtenforArenaHendelse" -> {
                val vedtakExtra = defaultObjectMapper.readValue<VedtakFattetUtenforArenaExtra>(extra!!)

                VedtakFattetUtenforArenaHendelse(
                    korrelasjonsId = korrelasjonsId,
                    ident = ident,
                    motattTidspunkt = motattTidspunkt,
                    referanseId = referanseId,
                    behandlingId = vedtakExtra.behandlingId,
                    søknadId = vedtakExtra.søknadId,
                    sakId = vedtakExtra.sakId,
                )
            }

            "NødbremsHendelse" -> {
                NødbremsHendelse(
                    korrelasjonsId = korrelasjonsId,
                    ident = ident,
                    motattTidspunkt = motattTidspunkt,
                    referanseId = referanseId,
                    startTidspunkt = motattTidspunkt,
                )
            }

            else -> {
                throw IllegalArgumentException("Unknown type: $type")
            }
        }
    }

    fun hentArbeidssøkerperioder(
        personId: Long,
        ident: String,
        tx: TransactionalSession,
    ): List<Arbeidssøkerperiode> =
        tx.run(
            queryOf(
                """
                SELECT * 
                FROM arbeidssoker
                WHERE person_id = :person_id
                """.trimIndent(),
                mapOf("person_id" to personId),
            ).map { tilArbeidsøkerperiode(it, ident) }
                .asList,
        )

    private fun tilArbeidsøkerperiode(
        row: Row,
        ident: String,
    ): Arbeidssøkerperiode =
        Arbeidssøkerperiode(
            periodeId = row.uuid("periode_id"),
            ident = ident,
            startTidspunkt = row.localDateTime("startet"),
            sluttTidspunkt = row.localDateTimeOrNull("avsluttet"),
            overtattBekreftelse = row.stringOrNull("overtatt_bekreftelse").toBooleanOrNull(),
            årsakTilUtmelding =
                row
                    .stringOrNull("aarsak_til_utmelding")
                    ?.let { Arbeidssøkerperiode.ÅrsakTilUtmelding.fromDbValue(it) },
        )

    private fun hentStatusHistorikk(
        personId: Long,
        tx: TransactionalSession,
    ): TemporalCollection<Status> =
        TemporalCollection<Status>().apply {
            tx.run(
                queryOf(
                    "SELECT * FROM status_historikk WHERE person_id = :person_id",
                    mapOf("person_id" to personId),
                ).map { row ->
                    val tidspunkt = row.localDateTime("dato")
                    val status = Status.valueOf(row.string("status"))
                    put(tidspunkt, status)
                }.asList,
            )
        }

    private fun lagreArbeidssøkerperiode(
        personId: Long,
        arbeidssøkerperiode: Arbeidssøkerperiode,
        tx: TransactionalSession,
    ) {
        tx.run(
            queryOf(
                """
                INSERT INTO arbeidssoker (periode_id, person_id, startet, avsluttet, overtatt_bekreftelse, aarsak_til_utmelding, sist_endret)
                VALUES (:periode_id, :person_id, :startet, :avsluttet, :overtatt_bekreftelse, :aarsak_til_utmelding, :sist_endret)
                ON CONFLICT (periode_id) 
                DO UPDATE SET 
                    person_id = EXCLUDED.person_id,
                    startet = EXCLUDED.startet,
                    avsluttet = EXCLUDED.avsluttet,
                    overtatt_bekreftelse = EXCLUDED.overtatt_bekreftelse,
                    aarsak_til_utmelding = EXCLUDED.aarsak_til_utmelding,
                    sist_endret = CASE 
                        WHEN EXCLUDED.person_id IS DISTINCT FROM arbeidssoker.person_id
                            OR EXCLUDED.startet IS DISTINCT FROM arbeidssoker.startet
                            OR EXCLUDED.avsluttet IS DISTINCT FROM arbeidssoker.avsluttet
                            OR EXCLUDED.overtatt_bekreftelse IS DISTINCT FROM arbeidssoker.overtatt_bekreftelse
                            OR EXCLUDED.aarsak_til_utmelding IS DISTINCT FROM arbeidssoker.aarsak_til_utmelding
                        THEN EXCLUDED.sist_endret
                        ELSE arbeidssoker.sist_endret
                    END
                """.trimIndent(),
                mapOf(
                    "periode_id" to arbeidssøkerperiode.periodeId,
                    "person_id" to personId,
                    "startet" to arbeidssøkerperiode.startTidspunkt,
                    "avsluttet" to arbeidssøkerperiode.sluttTidspunkt,
                    "overtatt_bekreftelse" to arbeidssøkerperiode.overtattBekreftelse,
                    "sist_endret" to LocalDateTime.now(),
                    "aarsak_til_utmelding" to arbeidssøkerperiode.årsakTilUtmelding?.dbValue,
                ),
            ).asUpdate,
        )
    }

    private fun lagreStatusHistorikk(
        personId: Long,
        dato: LocalDateTime,
        status: Status,
        tx: TransactionalSession,
    ) {
        tx.run(
            queryOf(
                """
                INSERT INTO status_historikk (person_id, dato, status)
                VALUES (:person_id, :dato, :status)
                ON CONFLICT (person_id, dato) DO NOTHING
                """.trimIndent(),
                mapOf("person_id" to personId, "dato" to dato, "status" to status.name),
            ).asUpdate,
        )
    }

    private fun hentAnsvarligSystem(
        ident: String,
        tx: TransactionalSession,
    ): String? =
        tx.run(
            queryOf("SELECT ansvarlig_system FROM personregister_person WHERE ident = :ident", mapOf("ident" to ident))
                .map { row -> row.stringOrNull("ansvarlig_system") }
                .asSingle,
        )

    private fun LocalDateTime.tilPostgresqlTimestamp() =
        when {
            this.toLocalDate().isEqual(LocalDate.MIN) -> {
                PGobject().apply {
                    type = "timestamp"
                    value = "-infinity"
                }
            }

            this.toLocalDate().isEqual(LocalDate.MAX) -> {
                PGobject().apply {
                    type = "timestamp"
                    value = "infinity"
                }
            }

            else -> {
                this
            }
        }

    private fun Row.fraPostgresqlTimestamp(kolonneNavn: String): LocalDateTime? =
        when (this.stringOrNull(kolonneNavn)) {
            "-infinity" -> LocalDateTime.MIN
            "infinity" -> LocalDateTime.MAX
            else -> this.localDateTimeOrNull(kolonneNavn)
        }

    companion object {
        val logger = KotlinLogging.logger {}
    }
}

private fun Int.validateRowsAffected(excepted: Int = 1) {
    if (this != excepted) throw RuntimeException("Expected $excepted but got $this")
}

private fun String?.toBooleanOrNull(): Boolean? = this?.let { this == "t" }

data class MeldegruppeExtra(
    val meldegruppeKode: String,
    val harMeldtSeg: Boolean? = null,
)

data class MeldepliktExtra(
    val statusMeldeplikt: Boolean,
    val harMeldtSeg: Boolean? = null,
)

data class VedtakExtra(
    val utfall: Boolean,
    val behandlingskjedeId: String? = null,
)

data class VedtakFattetUtenforArenaExtra(
    val behandlingId: String,
    val søknadId: String,
    val sakId: String,
)

class OptimisticLockingException(
    message: String,
) : RuntimeException(message)
