package io.github.liqihua.groundedrun.memory;

import io.github.liqihua.groundedrun.access.LibraryScope;
import io.github.liqihua.groundedrun.access.WorkAccess;
import io.github.liqihua.groundedrun.agent.AgentMemoryAccess;
import io.github.liqihua.groundedrun.retrieval.LocalEmbeddings;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.ObjectMapper;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.*;
import java.util.function.Supplier;

import static io.github.liqihua.groundedrun.access.LibraryAccess.Role.READER;
import static org.springframework.http.HttpStatus.*;

@Service
public class PersonalMemory {
    public record Target(UUID appId, UUID publication, UUID threadId) {}
    record Fact(String title, String body, Instant expiresAt, UUID revision) {}
    record Summary(UUID revision, Instant expiresAt) {}
    record Setting(UUID revision, Boolean enabled) {}
    record Entry(UUID id, UUID revision, String kind, String title, String body, UUID threadId,
                 int turns, boolean enabled, boolean available, Instant expiresAt, Instant updatedAt) {}
    record Hit(Entry entry, double score, String reason) {}
    private record Candidate(Entry entry, Float[] vector) {}
    private record Turn(UUID id, String question) {}

    public record Context(String prompt, int count, Runnable guard) {
        public static final Context EMPTY = new Context("", 0, () -> {});
        public void check() { guard.run(); }
    }

    private static final String OWNER = """
            m.tenant_id=:tenant AND m.workspace_id=:workspace AND m.library_id=:library AND m.username=:actor
            AND m.app_id IS NOT DISTINCT FROM :app AND m.publication IS NOT DISTINCT FROM :publication
            AND (m.thread_id IS NULL OR m.thread_id=:thread)
            """;
    private static final String VISIBLE = """
            NOT EXISTS (SELECT FROM unnest(m.source_ids) src(id) WHERE NOT EXISTS (
                SELECT FROM groundedrun.memory_turn t WHERE t.id=src.id AND t.thread_id=m.thread_id
                AND t.library_id=m.library_id AND t.username=m.username))
            """;
    private static final String CURRENT = " (m.expires_at IS NULL OR m.expires_at>clock_timestamp()) ";
    private static final String ELIGIBLE = OWNER + " AND m.enabled AND " + CURRENT + " AND " + VISIBLE;
    private static final String COLUMNS = """
            m.id,m.revision,m.kind,m.title,m.body,m.thread_id,cardinality(m.source_ids) turns,
            m.enabled,m.expires_at,m.updated_at
            """;

    private final NamedParameterJdbcTemplate db;
    private final WorkAccess work;
    private final AgentMemoryAccess agents;
    private final TransactionTemplate tx;
    private final LocalEmbeddings embeddings;
    private final ObjectMapper json;

    PersonalMemory(NamedParameterJdbcTemplate db, WorkAccess work, AgentMemoryAccess agents,
                   TransactionTemplate tx, LocalEmbeddings embeddings, ObjectMapper json) {
        this.db = db;
        this.work = work;
        this.agents = agents;
        this.tx = tx;
        this.embeddings = embeddings;
        this.json = json;
    }

    private MapSqlParameterSource params(LibraryScope s, Target target) {
        return new MapSqlParameterSource().addValue("tenant",s.tenant()).addValue("workspace",s.workspace())
                .addValue("library",s.library()).addValue("actor",s.username()).addValue("app",target.appId())
                .addValue("publication",target.publication()).addValue("thread",target.threadId());
    }

    private <T> T authorized(LibraryScope s, Target target, Supplier<T> action) {
        return tx.execute(status -> {
            work.fence(s, READER);
            agents.require(s,target.appId(),target.publication());
            if (target.threadId()!=null && (target.appId()!=null || !Boolean.TRUE.equals(db.queryForObject("""
                    SELECT EXISTS(SELECT FROM groundedrun.chat_thread WHERE id=:thread AND library_id=:library
                      AND username=:actor AND NOT evaluation)
                    """,params(s,target),Boolean.class)))) throw new ResponseStatusException(NOT_FOUND);
            return action.get();
        });
    }

    private static Entry entry(ResultSet rs) throws SQLException {
        boolean visible = rs.getBoolean("available");
        var expiry = rs.getTimestamp("expires_at");
        return new Entry(rs.getObject("id",UUID.class),rs.getObject("revision",UUID.class),rs.getString("kind"),
                rs.getString("title"),visible ? rs.getString("body") : "",rs.getObject("thread_id",UUID.class),
                rs.getInt("turns"),rs.getBoolean("enabled"),visible,expiry==null ? null : expiry.toInstant(),
                rs.getTimestamp("updated_at").toInstant());
    }

    List<Entry> list(LibraryScope s, Target target) {
        return authorized(s,target,() -> db.query("SELECT " + COLUMNS + ", " + VISIBLE +
                " AS available FROM groundedrun.personal_memory m WHERE " + OWNER + " AND " + CURRENT +
                " ORDER BY m.kind DESC,m.updated_at DESC",params(s,target),(rs,i) -> entry(rs)));
    }

    private static String text(String raw, int limit) {
        if (raw==null || raw.isBlank() || raw.length()>limit || raw.indexOf(0)>=0)
            throw new ResponseStatusException(BAD_REQUEST,"请填写 1 至 " + limit + " 个字符");
        return raw.strip();
    }

    private static Timestamp expiry(Instant time) {
        if (time==null) return null;
        if (!time.isAfter(Instant.now())) throw new ResponseStatusException(BAD_REQUEST,"过期时间必须晚于当前时间");
        return Timestamp.from(time);
    }

    void fact(LibraryScope s, Target target, UUID id, Fact fact) {
        if ((id==null)!=(fact.revision()==null)) throw new ResponseStatusException(BAD_REQUEST);
        save(s,target,id,fact.revision(),text(fact.title(),64),text(fact.body(),400),fact.expiresAt(),List.of());
    }

    // Deliberate, user-triggered snapshot. Refreshing never incorporates assistant output.
    void summarize(LibraryScope s, Target target, Summary summary) {
        if (target.threadId()==null) throw new ResponseStatusException(BAD_REQUEST,"请先选择会话");
        var turns = authorized(s,target,() -> db.query("""
                SELECT id,question FROM groundedrun.memory_turn
                WHERE library_id=:library AND username=:actor AND thread_id=:thread
                ORDER BY created_at DESC,id DESC LIMIT 24
                """,params(s,target),(rs,i) -> new Turn(rs.getObject(1,UUID.class),rs.getString(2))));
        var sources = new ArrayList<UUID>();
        var topics = new LinkedHashSet<String>();
        int remaining = 400;
        for (var turn : turns) {
            String question = turn.question().replaceAll("\\s+"," ").strip();
            if (topics.contains(question) || question.isEmpty()) continue;
            int length = Math.min(96,remaining);
            if (question.length()>length) {
                int end = length-1;
                if (Character.isHighSurrogate(question.charAt(end-1))) end--;
                question = question.substring(0,end) + "…";
            }
            if (!topics.add(question)) continue;
            sources.add(turn.id());
            remaining -= question.length()+1;
            if (remaining<16 || topics.size()==12) break;
        }
        if (sources.isEmpty()) throw new ResponseStatusException(CONFLICT,"会话没有可摘要的提问");
        save(s,target,null,summary.revision(),"会话摘要",String.join("\n",topics.reversed()),summary.expiresAt(),sources);
    }

    private void save(LibraryScope s, Target target, UUID id, UUID revision, String title, String body,
                      Instant expiresAt, List<UUID> sources) {
        boolean summary = !sources.isEmpty();
        var p = params(s,target).addValue("revision",revision).addValue("id",id)
                .addValue("deadline",expiry(expiresAt)).addValue("title",title).addValue("body",body)
                .addValue("kind",summary ? "SUMMARY" : "FACT").addValue("model",LocalEmbeddings.REVISION)
                .addValue("sources",sources.toArray(UUID[]::new));
        authorized(s,target,() -> {
            if (revision!=null) verifyRevision(p,summary);
            return null;
        });
        // Do not hold a membership or publication lock while ONNX is running.
        float[] vector = embeddings.passage(title+"\n"+body,s,null,"EMBEDDING.memory_index");
        p.addValue("vector",Arrays.toString(vector).replace('[','{').replace(']','}'));
        authorized(s,target,() -> {
            if (summary && db.queryForObject("""
                    SELECT count(*) FROM groundedrun.memory_turn WHERE thread_id=:thread AND id=ANY(:sources)
                    AND library_id=:library AND username=:actor
                    """,p,Integer.class)!=sources.size()) throw new WorkAccess.Revoked();
            if (revision==null) {
                // Serialize quota checks across concurrent tabs, only for this membership.
                db.queryForObject("""
                        SELECT 1 FROM groundedrun.library_member WHERE library_id=:library AND username=:actor FOR UPDATE
                        """,p,Integer.class);
                if (!summary && db.queryForObject("SELECT count(*) FROM groundedrun.personal_memory m WHERE " +
                        OWNER+" AND kind='FACT' AND "+CURRENT,p,Integer.class)>=100)
                    throw new ResponseStatusException(CONFLICT,"当前范围已保存 100 条事实，请先删除部分记忆");
                if (summary) db.update("DELETE FROM groundedrun.personal_memory m WHERE " + OWNER +
                        " AND m.thread_id=:thread AND NOT "+CURRENT,p);
                changed(db.update("""
                        INSERT INTO groundedrun.personal_memory(tenant_id,workspace_id,library_id,username,app_id,
                            publication,kind,title,body,thread_id,source_ids,expires_at,embedding,model)
                        VALUES(:tenant,:workspace,:library,:actor,:app,:publication,:kind,:title,:body,
                            CASE WHEN :kind='SUMMARY' THEN CAST(:thread AS uuid) END,:sources,:deadline,CAST(:vector AS real[]),:model)
                        ON CONFLICT (thread_id) DO NOTHING
                        """,p));
            } else {
                changed(db.update("""
                        UPDATE groundedrun.personal_memory m SET title=:title,body=:body,expires_at=:deadline,
                            source_ids=:sources,embedding=CAST(:vector AS real[]),model=:model,
                            updated_at=clock_timestamp(),revision=gen_random_uuid() WHERE
                        """ + OWNER + " AND " + CURRENT + " AND m.revision=:revision AND " + identity(summary),p));
            }
            return null;
        });
    }

    private static String identity(boolean summary) {
        return summary ? "m.kind='SUMMARY' AND m.thread_id=:thread" : "m.kind='FACT' AND m.id=:id";
    }

    private void verifyRevision(MapSqlParameterSource p, boolean summary) {
        var found = db.queryForList("SELECT m.revision FROM groundedrun.personal_memory m WHERE " +
                OWNER + " AND " + CURRENT + " AND " + identity(summary),p,UUID.class);
        if (found.isEmpty()) throw new ResponseStatusException(NOT_FOUND);
        if (!found.getFirst().equals(p.getValue("revision"))) changed(0);
    }

    private static void changed(int count) {
        if (count!=1) throw new ResponseStatusException(CONFLICT,"记忆已变更或失效，请刷新");
    }

    void change(LibraryScope s, Target target, UUID id, Setting setting, boolean remove) {
        if (setting.revision()==null || (!remove && setting.enabled()==null)) throw new ResponseStatusException(BAD_REQUEST);
        authorized(s,target,() -> {
            var p = params(s,target).addValue("id",id).addValue("revision",setting.revision()).addValue("enabled",setting.enabled());
            String operation = remove ? "DELETE FROM groundedrun.personal_memory m" :
                    "UPDATE groundedrun.personal_memory m SET enabled=:enabled,revision=gen_random_uuid(),updated_at=clock_timestamp()";
            changed(db.update(operation + " WHERE "+ OWNER + " AND m.id=:id AND m.revision=:revision AND " + CURRENT,p));
            return null;
        });
    }

    // Apply the full scope in SQL before comparing any vectors. Both storage profiles use the
    // same bounded set (100 facts + one thread snapshot). No personal text enters a shared index.
    List<Hit> rank(LibraryScope s, Target target, String raw, UUID run) {
        String query = text(raw,1024);
        var candidates = authorized(s,target,() -> db.query("SELECT " + COLUMNS + """
                ,true AS available,m.embedding FROM groundedrun.personal_memory m WHERE
                """ + ELIGIBLE + " AND model=:model ORDER BY updated_at DESC,id LIMIT 101",
                params(s,target).addValue("model",LocalEmbeddings.REVISION),
                (rs,i) -> new Candidate(entry(rs),(Float[])rs.getArray("embedding").getArray())));
        if (candidates.isEmpty()) return List.of();
        float[] vector = embeddings.passage(query,s,run,run==null ? "EMBEDDING.memory_preview" : "EMBEDDING.memory");
        List<Hit> hits = candidates.stream().map(c -> score(c,query,vector))
                .filter(h -> h.score()>=0.70 || !h.reason().equals("语义相似"))
                .sorted(Comparator.comparingDouble(Hit::score).reversed()).limit(3).toList();
        authorized(s,target,() -> {
            check(s,target,hits);
            return null;
        });
        return hits;
    }

    private static Hit score(Candidate c, String query, float[] vector) {
        var entry = c.entry();
        if (entry.threadId()!=null) return new Hit(entry,1,"当前会话");
        String title = entry.title().toLowerCase(Locale.ROOT);
        if (title.length()>=2 && query.toLowerCase(Locale.ROOT).contains(title)) return new Hit(entry,1,"标题命中");
        double dot=0, a=0, b=0;
        for (int i=0; i<vector.length; i++) {
            dot+=vector[i]*c.vector()[i];
            a+=vector[i]*vector[i];
            b+=c.vector()[i]*c.vector()[i];
        }
        double cosine = a*b>0 ? dot/Math.sqrt(a*b) : 0;
        return new Hit(entry,Math.min(1,cosine),"语义相似");
    }

    private void check(LibraryScope s, Target target, List<Hit> hits) {
        if (hits.isEmpty()) return;
        var p = params(s,target).addValue("revisions",hits.stream().map(h -> h.entry().revision()).toList());
        // In a publication transaction hold these exact revisions until the result commits.
        var current = db.queryForList("SELECT m.id FROM groundedrun.personal_memory m WHERE " +
                ELIGIBLE + " AND m.revision IN (:revisions) FOR SHARE OF m",p,UUID.class);
        if (current.size()!=hits.size()) throw new WorkAccess.Revoked();
    }

    public Context recall(LibraryScope s, Target target, String query, UUID run) {
        var hits = rank(s,target,query,run);
        if (hits.isEmpty()) return Context.EMPTY;
        var values = hits.stream().map(Hit::entry).map(e -> Map.of("title",e.title(),"text",e.body())).toList();
        String prompt = "个人记忆（仅供理解背景）："
                + json.writeValueAsString(values) + "\n";
        return new Context(prompt,hits.size(),() -> check(s,target,hits));
    }

    @Scheduled(fixedDelayString = "${groundedrun.memory.cleanup-ms:3600000}")
    void cleanup() {
        db.update("""
                DELETE FROM groundedrun.personal_memory WHERE id IN (
                    SELECT id FROM groundedrun.personal_memory WHERE expires_at<=now()
                    ORDER BY expires_at LIMIT 500 FOR UPDATE SKIP LOCKED)
                """,Map.of());
    }
}
