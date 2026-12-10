package com.recallcode.product;

import com.recallcode.common.ApiErrors;
import io.github.openspacedrepetition.Card;
import io.github.openspacedrepetition.CardAndReviewLog;
import io.github.openspacedrepetition.Rating;
import io.github.openspacedrepetition.Scheduler;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.net.URI;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1")
public class ProductController {
    private final JdbcTemplate db;
    private final boolean fuzzing;
    public ProductController(JdbcTemplate db,@Value("${app.fsrs-fuzzing:false}") boolean fuzzing){this.db=db;this.fuzzing=fuzzing;}

    public record Preferences(String timezone,int dailyLimit,double targetRetention,boolean aiConsent){}
    public record ProblemCreate(String catalogId,@Size(min=1,max=200) String title,String url,String difficulty,List<String> topics,@Size(max=500) String summary){}
    public record ProblemPatch(String notes,String status){}
    public record AttemptCreate(Instant attemptedAt,@NotBlank String outcome,@Min(0) @Max(600) Integer minutes,boolean hintsUsed,@Min(1) @Max(5) Integer confidence,@Size(max=20000) String code,@Size(max=20000) String approach,String stuckNote,String rating){}
    public record ReviewRequest(@NotBlank String rating,@NotNull UUID clientReviewId,@Min(0) long cardVersion,@Min(0) @Max(600) Integer minutes){}
    public record CardResult(Instant nextReviewAt,long scheduledDays,boolean duplicate){}

    @GetMapping("/topics") public List<Map<String,Object>> topics(){return db.queryForList("SELECT code,name FROM topics ORDER BY name");}
    @GetMapping("/problems/catalog") public List<Map<String,Object>> catalog(@RequestParam String q){
        String query=q.trim();if(query.length()<2||query.length()>100)throw ApiErrors.badRequest("VALIDATION","Search query must be between 2 and 100 characters");
        return db.queryForList("SELECT p.id,p.title,p.difficulty,coalesce(string_agg(pt.topic_code,',') FILTER (WHERE pt.topic_code IS NOT NULL),'') topics FROM problems p LEFT JOIN problem_topics pt ON pt.problem_id=p.id WHERE p.owner_id IS NULL AND lower(p.title) LIKE lower(?) GROUP BY p.id ORDER BY p.title LIMIT 20","%"+query+"%");
    }

    @GetMapping("/problems") public List<Map<String,Object>> problems(org.springframework.security.core.Authentication auth,
             @RequestParam(required=false) String status,@RequestParam(required=false) String difficulty,@RequestParam(required=false) String q){
        UUID user=userId(auth);
        return db.queryForList("""
          SELECT up.id id,p.id problem_id,p.title,p.url,p.difficulty,up.status,up.notes,
          coalesce(string_agg(DISTINCT pt.topic_code,',') FILTER (WHERE pt.topic_code IS NOT NULL),'') topics,
          rc.id card_id,rc.due_at,rc.version,
          (SELECT a.outcome FROM attempts a WHERE a.user_problem_id=up.id ORDER BY a.attempted_at DESC LIMIT 1) last_outcome
          FROM user_problems up JOIN problems p ON p.id=up.problem_id
          LEFT JOIN problem_topics pt ON pt.problem_id=p.id LEFT JOIN revision_cards rc ON rc.user_problem_id=up.id
          WHERE up.user_id=? AND (CAST(? AS text) IS NULL OR up.status=?) AND (CAST(? AS text) IS NULL OR p.difficulty=?) AND (CAST(? AS text) IS NULL OR lower(p.title) LIKE lower(?) OR lower(coalesce(array_to_string(ARRAY(SELECT pt2.topic_code FROM problem_topics pt2 WHERE pt2.problem_id=p.id), ' '),'')) LIKE lower(?))
          GROUP BY up.id,p.id,rc.id ORDER BY rc.due_at NULLS LAST,p.title
          """,user,status,status,difficulty,difficulty,q,q==null?null:"%"+q+"%",q==null?null:"%"+q+"%");
    }

    @PostMapping("/problems") @Transactional
    public ResponseEntity<Map<String,Object>> addProblem(org.springframework.security.core.Authentication auth,@Valid @RequestBody ProblemCreate body){
        UUID user=userId(auth); UUID problemId;
        if(body.catalogId()!=null){
            var ids=db.query("SELECT id FROM problems WHERE id=? AND owner_id IS NULL",(rs,n)->rs.getObject(1,UUID.class),UUID.fromString(body.catalogId()));
            if(ids.isEmpty())throw ApiErrors.notFound(); problemId=ids.getFirst();
        }else{
            if(body.title()==null||body.title().isBlank())throw ApiErrors.badRequest("VALIDATION","Title is required");
            String difficulty=normalizeDifficulty(body.difficulty());String url=normalizeUrl(body.url());
            String slug=body.title().trim().toLowerCase(java.util.Locale.ROOT).replaceAll("[^a-z0-9]+","-").replaceAll("^-|-$","");
            problemId=UUID.randomUUID();
            db.update("INSERT INTO problems(id,owner_id,title,url,slug,platform,difficulty,summary) VALUES (?,?,?,?,?,'CUSTOM',?,?)",problemId,user,body.title().trim(),url,slug,difficulty,body.summary());
            if(body.topics()!=null)for(String topic:body.topics()) {
                if(db.queryForList("SELECT code FROM topics WHERE code=?",topic.trim().toUpperCase(java.util.Locale.ROOT)).isEmpty())throw ApiErrors.badRequest("TOPIC","Choose a topic from the list");
                db.update("INSERT INTO problem_topics(problem_id,topic_code) VALUES (?,?)",problemId,topic.trim().toUpperCase(java.util.Locale.ROOT));
            }
        }
        UUID userProblem=UUID.randomUUID();db.update("INSERT INTO user_problems(id,user_id,problem_id) VALUES (?,?,?)",userProblem,user,problemId);
        return ResponseEntity.status(HttpStatus.CREATED).body(Map.of("id",userProblem,"problemId",problemId));
    }

    @GetMapping("/problems/{id}") public Map<String,Object> getProblem(org.springframework.security.core.Authentication auth,@PathVariable UUID id){
        var rows=db.query("SELECT up.id,p.id problem_id,p.title,p.url,p.difficulty,p.summary,up.notes,up.status,rc.id card_id,rc.due_at,rc.version FROM user_problems up JOIN problems p ON p.id=up.problem_id LEFT JOIN revision_cards rc ON rc.user_problem_id=up.id WHERE up.id=? AND up.user_id=?",(rs,n)->Map.<String,Object>of("id",rs.getObject("id"),"problemId",rs.getObject("problem_id"),"title",rs.getString("title"),"difficulty",rs.getString("difficulty"),"status",rs.getString("status"),"notes",rs.getString("notes") == null?"":rs.getString("notes")),id,userId(auth));
        if(rows.isEmpty())throw ApiErrors.notFound();return rows.getFirst();
    }

    @PatchMapping("/problems/{id}") @Transactional public ResponseEntity<Void> patchProblem(org.springframework.security.core.Authentication auth,@PathVariable UUID id,@RequestBody ProblemPatch body){
        if(body.status()!=null&&!List.of("ACTIVE","ARCHIVED").contains(body.status()))throw ApiErrors.badRequest("VALIDATION","Status must be ACTIVE or ARCHIVED");
        int changed=db.update("UPDATE user_problems SET notes=coalesce(?,notes),status=coalesce(?,status),updated_at=now() WHERE id=? AND user_id=?",body.notes(),body.status(),id,userId(auth));if(changed==0)throw ApiErrors.notFound();return ResponseEntity.ok().build();
    }
    @DeleteMapping("/problems/{id}") @Transactional public ResponseEntity<Void> deleteProblem(org.springframework.security.core.Authentication auth,@PathVariable UUID id){int n=db.update("DELETE FROM user_problems WHERE id=? AND user_id=?",id,userId(auth));if(n==0)throw ApiErrors.notFound();return ResponseEntity.noContent().build();}

    @PostMapping("/problems/{id}/attempts") @Transactional
    public ResponseEntity<Map<String,Object>> addAttempt(org.springframework.security.core.Authentication auth,@PathVariable UUID id,
           @RequestHeader("Idempotency-Key") UUID idempotency,@Valid @RequestBody AttemptCreate body){
        UUID user=userId(auth);
        var duplicate=db.query("SELECT id,user_problem_id FROM attempts WHERE user_id=? AND idempotency_key=?",(rs,n)->Map.of("id",rs.getObject("id"),"userProblemId",rs.getObject("user_problem_id")),user,idempotency);
        if(!duplicate.isEmpty())return ResponseEntity.ok(duplicate.getFirst());
        var owned=db.query("SELECT id FROM user_problems WHERE id=? AND user_id=? AND status='ACTIVE' FOR UPDATE",(rs,n)->rs.getObject(1,UUID.class),id,user);
        if(owned.isEmpty())throw ApiErrors.notFound();
        Instant now=Instant.now();Instant at=body.attemptedAt()==null?now:body.attemptedAt();if(at.isAfter(now))throw ApiErrors.badRequest("VALIDATION","Attempt date cannot be in the future");
        if(!List.of("SOLVED","SOLVED_WITH_HELP","FAILED").contains(body.outcome()))throw ApiErrors.badRequest("VALIDATION","Outcome is invalid");
        UUID attempt=UUID.randomUUID();
        db.update("INSERT INTO attempts(id,user_id,user_problem_id,attempted_at,outcome,minutes,hints_used,confidence,code,approach,stuck_note,idempotency_key) VALUES (?,?,?,?,?,?,?,?,?,?,?,?)",attempt,user,id,Timestamp.from(at),body.outcome(),body.minutes(),body.hintsUsed(),body.confidence(),body.code(),body.approach(),body.stuckNote(),idempotency);
        var cards=db.query("SELECT id FROM revision_cards WHERE user_problem_id=?",(rs,n)->rs.getObject(1,UUID.class),id);
        Instant due=null;
        if(cards.isEmpty()){
            if(body.rating()==null)throw ApiErrors.badRequest("RATING_REQUIRED","A rating is required when starting a revision schedule");
            Card card=Card.builder().build(); CardAndReviewLog result=scheduler(retention(user),false).reviewCard(card,fsrsRating(body.rating()));
            card=result.card(); due=card.getDue();UUID cardId=UUID.randomUUID();
            db.update("INSERT INTO revision_cards(id,user_id,user_problem_id,fsrs_card,due_at,last_reviewed_at) VALUES (?,?,?,?::jsonb,?,?)",cardId,user,id,card.toJson(),Timestamp.from(due),Timestamp.from(at));
            logReview(user,cardId,UUID.nameUUIDFromBytes(attempt.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8)),body.rating(),at,0,due,false,result);
        }
        return ResponseEntity.status(201).body(Map.of("id",attempt,"nextReviewAt",due==null?"scheduled":due.toString()));
    }

    @GetMapping("/problems/{id}/attempts") public List<Map<String,Object>> attempts(org.springframework.security.core.Authentication auth,@PathVariable UUID id){return db.queryForList("SELECT id,attempted_at,outcome,minutes,hints_used,confidence,language,approach,stuck_note,created_at FROM attempts WHERE user_problem_id=? AND user_id=? ORDER BY attempted_at DESC LIMIT 100",id,userId(auth));}
    @GetMapping("/attempts/{id}") public Map<String,Object> getAttempt(org.springframework.security.core.Authentication auth,@PathVariable UUID id){
        var rows=db.query("SELECT * FROM attempts WHERE id=? AND user_id=?",(rs,n)->{var map=new java.util.LinkedHashMap<String,Object>();map.put("id",rs.getObject("id"));map.put("attemptedAt",rs.getTimestamp("attempted_at").toInstant());map.put("outcome",rs.getString("outcome"));map.put("minutes",rs.getObject("minutes"));map.put("hintsUsed",rs.getBoolean("hints_used"));map.put("confidence",rs.getObject("confidence"));map.put("code",rs.getString("code"));map.put("approach",rs.getString("approach"));map.put("stuckNote",rs.getString("stuck_note"));return map;},id,userId(auth));if(rows.isEmpty())throw ApiErrors.notFound();return rows.getFirst();
    }
    @PatchMapping("/attempts/{id}") public ResponseEntity<Void> patchAttempt(org.springframework.security.core.Authentication auth,@PathVariable UUID id,@RequestBody Map<String,String> body){int n=db.update("UPDATE attempts SET approach=coalesce(?,approach),code=coalesce(?,code),stuck_note=coalesce(?,stuck_note) WHERE id=? AND user_id=?",body.get("approach"),body.get("code"),body.get("stuckNote"),id,userId(auth));if(n==0)throw ApiErrors.notFound();return ResponseEntity.ok().build();}
    @DeleteMapping("/attempts/{id}") public ResponseEntity<Void> deleteAttempt(org.springframework.security.core.Authentication auth,@PathVariable UUID id){int n=db.update("DELETE FROM attempts WHERE id=? AND user_id=?",id,userId(auth));if(n==0)throw ApiErrors.notFound();return ResponseEntity.noContent().build();}

    @GetMapping("/revisions/today") public Map<String,Object> today(org.springframework.security.core.Authentication auth){
        UUID user=userId(auth);Preferences p=preferences(user);ZoneId zone=ZoneId.of(p.timezone());LocalDate date=LocalDate.now(zone);Instant start=date.atStartOfDay(zone).toInstant();Instant end=date.plusDays(1).atStartOfDay(zone).toInstant();
        int done=db.queryForObject("SELECT count(*) FROM revision_logs WHERE user_id=? AND reviewed_at>=? AND reviewed_at<? AND was_due",Integer.class,user,Timestamp.from(start),Timestamp.from(end));
        int waiting=db.queryForObject("SELECT count(*) FROM revision_cards rc JOIN user_problems up ON up.id=rc.user_problem_id WHERE rc.user_id=? AND rc.due_at<=? AND NOT rc.suspended AND up.status='ACTIVE'",Integer.class,user,Timestamp.from(end));
        int slots=Math.max(0,p.dailyLimit()-done);
        List<Map<String,Object>> items=db.query("""
          SELECT rc.id card_id,up.id problem_id,p.title,p.url,rc.version,rc.due_at
          FROM revision_cards rc JOIN user_problems up ON up.id=rc.user_problem_id
          JOIN problems p ON p.id=up.problem_id
          WHERE rc.user_id=? AND rc.due_at<=? AND NOT rc.suspended AND up.status='ACTIVE'
          ORDER BY rc.due_at LIMIT ?
          """,(rs,n)->Map.of("cardId",rs.getObject("card_id"),"problemId",rs.getObject("problem_id"),"title",rs.getString("title"),"url",rs.getString("url")==null?"":rs.getString("url"),"version",rs.getLong("version"),"dueAt",rs.getTimestamp("due_at").toInstant()),user,Timestamp.from(end),slots);
        return Map.of("limit",p.dailyLimit(),"doneToday",done,"waiting",waiting,"items",items);
    }

    @PostMapping("/revisions/{cardId}/reviews") @Transactional public CardResult review(org.springframework.security.core.Authentication auth,@PathVariable UUID cardId,@Valid @RequestBody ReviewRequest body){
        UUID user=userId(auth);var prior=db.query("SELECT next_review_at,scheduled_days FROM revision_logs WHERE user_id=? AND client_review_id=?",(rs,n)->new CardResult(rs.getTimestamp(1).toInstant(),Math.round(rs.getDouble(2)),true),user,body.clientReviewId());if(!prior.isEmpty())return prior.getFirst();
        var rows=db.query("SELECT fsrs_card::text card_json,due_at,version,suspended,user_problem_id FROM revision_cards WHERE id=? AND user_id=? FOR UPDATE",(rs,n)->new CardRow(rs.getString("card_json"),rs.getTimestamp("due_at").toInstant(),rs.getLong("version"),rs.getBoolean("suspended"),rs.getObject("user_problem_id",UUID.class)),cardId,user);
        if(rows.isEmpty())throw ApiErrors.notFound();CardRow row=rows.getFirst();if(row.version()!=body.cardVersion())throw new ApiErrors.ApiException(HttpStatus.CONFLICT,"STALE_CARD","This review changed in another tab. Refresh the queue.");if(row.suspended())throw new ApiErrors.ApiException(HttpStatus.UNPROCESSABLE_ENTITY,"SUSPENDED","This card is suspended");
        Instant now=Instant.now();LocalDate local=LocalDate.now(ZoneId.of(preferences(user).timezone()));Instant day=local.atStartOfDay(ZoneId.of(preferences(user).timezone())).toInstant();int reviewedToday=db.queryForObject("SELECT count(*) FROM revision_logs WHERE card_id=? AND reviewed_at>=? AND was_due",Integer.class,cardId,Timestamp.from(day));if(reviewedToday>0)throw new ApiErrors.ApiException(HttpStatus.CONFLICT,"ALREADY_REVIEWED","This card was already reviewed today");
        Card card=Card.fromJson(row.cardJson());Scheduler scheduler=scheduler(retention(user),fuzzing);CardAndReviewLog result=scheduler.reviewCard(card,fsrsRating(body.rating()));Card next=result.card();Instant due=next.getDue();long days=Math.max(0,Duration.between(now,due).toDays());
        db.update("UPDATE revision_cards SET fsrs_card=?::jsonb,due_at=?,last_reviewed_at=?,version=version+1 WHERE id=? AND user_id=?",next.toJson(),Timestamp.from(due),Timestamp.from(now),cardId,user);
        logReview(user,cardId,body.clientReviewId(),body.rating(),now,Duration.between(row.dueAt(),now).toSeconds()/86400d,due,true,result,body.minutes());
        return new CardResult(due,days,false);
    }
    @PostMapping("/revisions/{cardId}/postpone") public Map<String,Instant> postpone(org.springframework.security.core.Authentication auth,@PathVariable UUID cardId,@RequestBody Map<String,Integer> body){int days=body.getOrDefault("days",0);if(days<1||days>14)throw ApiErrors.badRequest("VALIDATION","Days must be 1 through 14");int n=db.update("UPDATE revision_cards SET due_at=greatest(due_at,now())+(? * interval '1 day'),version=version+1 WHERE id=? AND user_id=? AND NOT suspended",days,cardId,userId(auth));if(n==0)throw ApiErrors.notFound();return Map.of("dueAt",db.queryForObject("SELECT due_at FROM revision_cards WHERE id=?",Instant.class,cardId));}
    @PostMapping("/revisions/{cardId}/suspend") public ResponseEntity<Void> suspend(org.springframework.security.core.Authentication auth,@PathVariable UUID cardId){return setSuspended(auth,cardId,true);}
    @PostMapping("/revisions/{cardId}/resume") public ResponseEntity<Void> resume(org.springframework.security.core.Authentication auth,@PathVariable UUID cardId){return setSuspended(auth,cardId,false);}
    private ResponseEntity<Void> setSuspended(org.springframework.security.core.Authentication auth,UUID card,boolean value){int n=db.update("UPDATE revision_cards SET suspended=?,version=version+1 WHERE id=? AND user_id=?",value,card,userId(auth));if(n==0)throw ApiErrors.notFound();return ResponseEntity.noContent().build();}

    @GetMapping("/analytics/summary") public Map<String,Object> summary(org.springframework.security.core.Authentication auth,@RequestParam(defaultValue="30") int days){if(!List.of(7,30,90).contains(days))throw ApiErrors.badRequest("VALIDATION","Days must be 7, 30, or 90");UUID user=userId(auth);var rows=db.query("SELECT count(*) FILTER(WHERE was_due) reviews,count(*) FILTER(WHERE rating IN ('HARD','GOOD','EASY') AND was_due) recalled,count(*) FILTER(WHERE was_due) sample FROM revision_logs WHERE user_id=? AND reviewed_at>=now()-(? * interval '1 day')",(rs,n)->Map.<String,Object>of("reviews",rs.getLong("reviews"),"recalled",rs.getLong("recalled"),"sample",rs.getLong("sample")),user,days);var totals=rows.getFirst();long sample=((Number)totals.get("sample")).longValue(),recalled=((Number)totals.get("recalled")).longValue();int problems=db.queryForObject("SELECT count(*) FROM user_problems WHERE user_id=? AND status='ACTIVE'",Integer.class,user);int attempts=db.queryForObject("SELECT count(*) FROM attempts WHERE user_id=? AND attempted_at>=now()-(? * interval '1 day')",Integer.class,user,days);int minutes=db.queryForObject("SELECT coalesce(sum(minutes),0) FROM attempts WHERE user_id=? AND attempted_at>=now()-(? * interval '1 day')",Integer.class,user,days);var result=new java.util.LinkedHashMap<String,Object>();result.put("reviews",totals.get("reviews"));result.put("recallRate",sample>=5?(double)recalled/sample:null);result.put("sample",sample);result.put("problems",problems);result.put("attempts",attempts);result.put("minutes",minutes);return result;}
    @GetMapping("/analytics/topics")
    public List<Map<String,Object>> topics(org.springframework.security.core.Authentication auth){
        UUID user=userId(auth);
        return db.queryForList("""
          SELECT t.code topic,t.name,count(DISTINCT a.id) attempts,
            count(DISTINCT rl.id) FILTER(WHERE rl.was_due) reviews,
            count(DISTINCT rl.id) FILTER(WHERE rl.was_due AND rl.rating IN ('HARD','GOOD','EASY')) recalled
          FROM user_problems up JOIN problems p ON p.id=up.problem_id
          JOIN problem_topics pt ON pt.problem_id=p.id JOIN topics t ON t.code=pt.topic_code
          LEFT JOIN attempts a ON a.user_problem_id=up.id
          LEFT JOIN revision_cards rc ON rc.user_problem_id=up.id
          LEFT JOIN revision_logs rl ON rl.card_id=rc.id AND rl.user_id=?
          WHERE up.user_id=? GROUP BY t.code,t.name ORDER BY attempts DESC,t.name
          """,user,user);
    }
    @GetMapping("/analytics/retention")
    public List<Map<String,Object>> retention(org.springframework.security.core.Authentication auth,@RequestParam(defaultValue="90") int days){
        if(!List.of(7,30,90).contains(days))throw ApiErrors.badRequest("VALIDATION","Days must be 7, 30, or 90");
        return db.queryForList("""
          SELECT date_trunc('week',reviewed_at)::date week,
            count(*) FILTER(WHERE rating IN ('HARD','GOOD','EASY')) recalled,count(*) total
          FROM revision_logs WHERE user_id=? AND was_due
            AND reviewed_at>=now()-(? * interval '1 day')
          GROUP BY date_trunc('week',reviewed_at) ORDER BY week
          """,userId(auth),days);
    }
    @GetMapping("/analytics/mistakes") public List<Map<String,Object>> mistakes(org.springframework.security.core.Authentication auth){return db.queryForList("SELECT mc.code category,mc.name,count(*) count FROM analysis_mistakes am JOIN ai_analyses aa ON aa.id=am.analysis_id JOIN mistake_categories mc ON mc.code=am.category_code WHERE aa.user_id=? AND (am.source='USER' OR am.feedback='AGREE') GROUP BY mc.code,mc.name ORDER BY count DESC",userId(auth));}
    @GetMapping("/mistake-categories") public List<Map<String,Object>> mistakeCategories(){return db.queryForList("SELECT code,name,description FROM mistake_categories ORDER BY name");}

    private Preferences preferences(UUID user){return db.queryForObject("SELECT timezone,daily_limit,target_retention,ai_consent_at IS NOT NULL FROM user_preferences WHERE user_id=?",(rs,n)->new Preferences(rs.getString(1),rs.getInt(2),rs.getDouble(3),rs.getBoolean(4)),user);}
    private double retention(UUID user){return db.queryForObject("SELECT target_retention FROM user_preferences WHERE user_id=?",Double.class,user);}
    private Scheduler scheduler(double retention,boolean fuzz){return Scheduler.builder().desiredRetention(retention).learningSteps(new Duration[]{}).relearningSteps(new Duration[]{}).maximumInterval(180).enableFuzzing(fuzz).build();}
    private static Rating fsrsRating(String rating){try{return Rating.valueOf(rating);}catch(Exception e){throw ApiErrors.badRequest("VALIDATION","Rating must be AGAIN, HARD, GOOD, or EASY");}}
    private void logReview(UUID user,UUID card,UUID client,String rating,Instant at,double elapsed,Instant due,boolean wasDue,CardAndReviewLog result){logReview(user,card,client,rating,at,elapsed,due,wasDue,result,null);}
    private void logReview(UUID user,UUID card,UUID client,String rating,Instant at,double elapsed,Instant due,boolean wasDue,CardAndReviewLog result,Integer minutes){double days=Math.max(0,Duration.between(at,due).toSeconds()/86400d);String json="{\"nextReviewAt\":\""+due+"\",\"scheduledDays\":"+days+"}";db.update("INSERT INTO revision_logs(user_id,card_id,client_review_id,rating,reviewed_at,minutes,elapsed_days,scheduled_days,was_due,next_review_at,result) VALUES (?,?,?,?,?,?,?,?,?,?,?::jsonb)",user,card,client,rating,Timestamp.from(at),minutes,elapsed,days,wasDue,Timestamp.from(due),json);}
    private static UUID userId(org.springframework.security.core.Authentication auth){try{return UUID.fromString(auth.getName());}catch(Exception e){throw ApiErrors.notFound();}}
    private static String normalizeDifficulty(String raw){if(raw==null)throw ApiErrors.badRequest("VALIDATION","Difficulty is required");String v=raw.toUpperCase(java.util.Locale.ROOT);if(!List.of("EASY","MEDIUM","HARD").contains(v))throw ApiErrors.badRequest("VALIDATION","Difficulty is invalid");return v;}
    private static String normalizeUrl(String value){if(value==null||value.isBlank())return null;try{URI uri=URI.create(value.trim());if(!"https".equalsIgnoreCase(uri.getScheme())||uri.getHost()==null)throw new Exception();return "https://"+uri.getHost().toLowerCase(java.util.Locale.ROOT)+(uri.getPort()>0&&uri.getPort()!=443?":"+uri.getPort():"")+((uri.getPath()==null?"":uri.getPath()).replaceAll("/$",""));}catch(Exception e){throw ApiErrors.badRequest("VALIDATION","URL must be a valid HTTPS address");}}
    private record CardRow(String cardJson,Instant dueAt,long version,boolean suspended,UUID userProblemId){}
}
