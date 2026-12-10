package com.recallcode.analysis;

import com.recallcode.common.ApiErrors;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.time.LocalDate;
import java.time.ZoneId;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1")
public class AnalysisController {
    private static final String PROMPT_VERSION="v1";
    private final JdbcTemplate db; private final boolean enabled; private final int dailyCap; private final int globalCap; private final String model;
    public AnalysisController(JdbcTemplate db,@Value("${app.ai.enabled:false}") boolean enabled,@Value("${app.ai.daily-cap:5}") int dailyCap,@Value("${app.ai.global-daily-cap:1000}") int globalCap,@Value("${app.ai.model:gemini-3.1-flash-lite}") String model){this.db=db;this.enabled=enabled;this.dailyCap=dailyCap;this.globalCap=globalCap;this.model=model;}
    public record FeedbackItem(@NotBlank String mistakeId,@NotBlank String feedback){}
    public record AddedFinding(@NotBlank String category,@NotBlank @Size(max=500) String note){}
    public record FeedbackRequest(List<@Valid FeedbackItem> items,List<@Valid AddedFinding> added){}

    @PostMapping("/attempts/{attemptId}/analyses") @Transactional
    public ResponseEntity<?> analyse(Authentication auth,@PathVariable UUID attemptId){
        if(!enabled)throw new ApiErrors.ApiException(HttpStatus.SERVICE_UNAVAILABLE,"AI_DISABLED","AI diagnosis is not enabled");
        UUID user=userId(auth);
        var rows=db.query("SELECT a.id,a.code,a.approach,a.stuck_note,up.id user_problem_id,p.title,p.difficulty,p.summary FROM attempts a JOIN user_problems up ON up.id=a.user_problem_id JOIN problems p ON p.id=up.problem_id WHERE a.id=? AND a.user_id=?",(rs,n)->new AttemptData(rs.getObject("id",UUID.class),rs.getString("code"),rs.getString("approach"),rs.getString("stuck_note"),rs.getObject("user_problem_id",UUID.class),rs.getString("title"),rs.getString("difficulty"),rs.getString("summary")),attemptId,user);
        if(rows.isEmpty())throw ApiErrors.notFound();AttemptData a=rows.getFirst();String code=limit(a.code(),20000);String approach=limit(a.approach(),20000);String note=limit(a.stuckNote(),20000);
        if((code==null||code.isBlank())&&(approach==null||approach.isBlank())&&(note==null||note.isBlank()))throw new ApiErrors.ApiException(HttpStatus.UNPROCESSABLE_ENTITY,"NO_CONTENT","Add code or an approach before requesting an analysis");
        Boolean consent=db.queryForObject("SELECT ai_consent_at IS NOT NULL FROM user_preferences WHERE user_id=?",Boolean.class,user);if(!Boolean.TRUE.equals(consent))throw new ApiErrors.ApiException(HttpStatus.FORBIDDEN,"CONSENT_REQUIRED","Enable AI consent in your preferences before analysis");
        String hash=sha256(user+"\n"+normalize(code)+"\n"+normalize(approach)+"\n"+normalize(note)+"\n"+PROMPT_VERSION+"\n"+model);
        var cached=db.query("SELECT id FROM ai_analyses WHERE user_id=? AND input_hash=? AND status='SUCCEEDED' ORDER BY created_at DESC LIMIT 1",(rs,n)->rs.getObject(1,UUID.class),user,hash);
        if(!cached.isEmpty())return ResponseEntity.ok(getAnalysis(auth,cached.getFirst()));
        var running=db.query("SELECT id FROM ai_analyses WHERE attempt_id=? AND status IN ('PENDING','RUNNING')",(rs,n)->rs.getObject(1,UUID.class),attemptId);if(!running.isEmpty())throw new ApiErrors.ApiException(HttpStatus.CONFLICT,"ANALYSIS_RUNNING","An analysis is already in progress for this attempt");
        LocalDate userDate=LocalDate.now(ZoneId.of(db.queryForObject("SELECT timezone FROM user_preferences WHERE user_id=?",String.class,user)));
        var userReservation=db.query("INSERT INTO ai_daily_usage(user_id,usage_date,reserved_count) VALUES (?,?,1) ON CONFLICT(user_id,usage_date) DO UPDATE SET reserved_count=ai_daily_usage.reserved_count+1 WHERE ai_daily_usage.reserved_count<? RETURNING reserved_count",(rs,n)->rs.getInt(1),user,userDate,dailyCap);
        if(userReservation.isEmpty())throw new ApiErrors.ApiException(HttpStatus.TOO_MANY_REQUESTS,"AI_QUOTA","Daily analysis quota reached");
        LocalDate globalDate=LocalDate.now(java.time.ZoneOffset.UTC);
        var globalReservation=db.query("INSERT INTO ai_global_daily_usage(usage_date,reserved_count) VALUES (?,1) ON CONFLICT(usage_date) DO UPDATE SET reserved_count=ai_global_daily_usage.reserved_count+1 WHERE ai_global_daily_usage.reserved_count<? RETURNING reserved_count",(rs,n)->rs.getInt(1),globalDate,globalCap);
        if(globalReservation.isEmpty())throw new ApiErrors.ApiException(HttpStatus.TOO_MANY_REQUESTS,"AI_CAP","Daily AI capacity reached");
        UUID id=UUID.randomUUID();
        try {db.update("INSERT INTO ai_analyses(id,user_id,attempt_id,status,input_hash,usage_date,global_usage_date,provider,model,prompt_version) VALUES (?,?,?,'PENDING',?,?,?, 'GOOGLE_GENAI',?,?)",id,user,attemptId,hash,userDate,globalDate,model,PROMPT_VERSION);}
        catch(DuplicateKeyException e){throw new ApiErrors.ApiException(HttpStatus.CONFLICT,"ANALYSIS_RUNNING","An analysis is already in progress for this attempt");}
        return ResponseEntity.accepted().body(Map.of("id",id,"status","PENDING"));
    }
    @GetMapping("/attempts/{attemptId}/analyses") public List<Map<String,Object>> forAttempt(Authentication auth,@PathVariable UUID attemptId){UUID user=userId(auth);return db.queryForList("SELECT id,status,verdict,created_at \"createdAt\",error_code FROM ai_analyses WHERE user_id=? AND attempt_id=? ORDER BY created_at DESC",user,attemptId);}
    @GetMapping("/analyses/{id}") public Map<String,Object> getAnalysis(Authentication auth,@PathVariable UUID id){
        UUID user=userId(auth);var rows=db.query("SELECT id,attempt_id,status,verdict,result::text result,error_code,created_at FROM ai_analyses WHERE id=? AND user_id=?",(rs,n)->new AnalysisRow(rs.getObject("id",UUID.class),rs.getObject("attempt_id",UUID.class),rs.getString("status"),rs.getString("verdict"),rs.getString("result"),rs.getString("error_code"),rs.getTimestamp("created_at").toInstant()),id,user);
        if(rows.isEmpty())throw ApiErrors.notFound();AnalysisRow row=rows.getFirst();var findings=db.queryForList("SELECT id,category_code category,source,severity,line_start,line_end,explanation,counterexample::text counterexample,hint,confidence,feedback FROM analysis_mistakes WHERE analysis_id=? ORDER BY source,id",id);
        return Map.of("id",row.id(),"attemptId",row.attemptId(),"status",row.status(),"verdict",row.verdict()==null?"":row.verdict(),"result",row.result()==null?"":row.result(),"errorCode",row.errorCode()==null?"":row.errorCode(),"createdAt",row.createdAt(),"mistakes",findings);
    }
    @PutMapping("/analyses/{id}/feedback") @Transactional public Map<String,Object> feedback(Authentication auth,@PathVariable UUID id,@RequestBody FeedbackRequest body){UUID user=userId(auth);String status=db.query("SELECT status FROM ai_analyses WHERE id=? AND user_id=?",(rs,n)->rs.getString(1),id,user).stream().findFirst().orElseThrow(ApiErrors::notFound);if(!"SUCCEEDED".equals(status))throw new ApiErrors.ApiException(HttpStatus.UNPROCESSABLE_ENTITY,"NOT_READY","Feedback is available after analysis finishes");
        if(body.items()!=null)for(var item:body.items()){if(!List.of("AGREE","DISAGREE").contains(item.feedback()))throw ApiErrors.badRequest("VALIDATION","Feedback must be AGREE or DISAGREE");int n=db.update("UPDATE analysis_mistakes SET feedback=? WHERE id=? AND analysis_id=? AND source='AI'",item.feedback(),UUID.fromString(item.mistakeId()),id);if(n==0)throw ApiErrors.notFound();}
        if(body.added()!=null)for(var added:body.added()){String category=added.category().toUpperCase(java.util.Locale.ROOT);int exists=db.queryForObject("SELECT count(*) FROM mistake_categories WHERE code=?",Integer.class,category);if(exists==0)throw ApiErrors.badRequest("VALIDATION","Unknown mistake category");db.update("INSERT INTO analysis_mistakes(analysis_id,category_code,source,explanation) VALUES (?,?,'USER',?)",id,category,added.note());}
        return getAnalysis(auth,id);
    }
    private static String limit(String s,int max){return s==null?null:s.substring(0,Math.min(s.length(),max));}
    private static String normalize(String s){return s==null?"":s.replaceAll("\\s+"," ").trim();}
    static String sha256(String value){try{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));}catch(Exception e){throw new IllegalStateException(e);}}
    private static UUID userId(Authentication auth){try{return UUID.fromString(auth.getName());}catch(Exception e){throw ApiErrors.notFound();}}
    private record AttemptData(UUID id,String code,String approach,String stuckNote,UUID userProblem,String title,String difficulty,String summary){}
    private record AnalysisRow(UUID id,UUID attemptId,String status,String verdict,String result,String errorCode,java.time.Instant createdAt){}
}
