package com.recallcode.user;

import com.recallcode.auth.AuthException;
import com.recallcode.common.ApiErrors;
import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.time.ZoneId;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/users")
public class UserController {
    private final JdbcTemplate db; private final PasswordEncoder passwords;
    public UserController(JdbcTemplate db,PasswordEncoder passwords){this.db=db;this.passwords=passwords;}
    public record ProfilePatch(@Size(min=1,max=80) String name){}
    public record PreferencesRequest(@NotBlank String timezone,@Min(1) @Max(10) int dailyLimit,@DecimalMin("0.80") @DecimalMax("0.95") double targetRetention,boolean aiConsent){}
    public record PasswordChange(@NotBlank String current,@NotBlank @Size(min=10,max=72) String next){}
    public record DeleteRequest(@NotBlank String password){}

    @GetMapping("/me") public Map<String,Object> me(Authentication auth){UUID id=id(auth);var rows=db.query("SELECT id,name,email FROM users WHERE id=?",(rs,n)->Map.<String,Object>of("id",rs.getObject("id"),"name",rs.getString("name"),"email",rs.getString("email")),id);if(rows.isEmpty())throw ApiErrors.notFound();return rows.getFirst();}
    @PatchMapping("/me") public Map<String,Object> patchMe(Authentication auth,@Valid @RequestBody ProfilePatch body){UUID id=id(auth);if(body.name()!=null){if(body.name().isBlank())throw ApiErrors.badRequest("VALIDATION","Name is required");db.update("UPDATE users SET name=?,updated_at=now() WHERE id=?",body.name().trim(),id);}return me(auth);}
    @GetMapping("/me/preferences") public Map<String,Object> preferences(Authentication auth){UUID id=id(auth);return db.queryForMap("SELECT timezone,daily_limit \"dailyLimit\",target_retention \"targetRetention\",ai_consent_at IS NOT NULL \"aiConsent\" FROM user_preferences WHERE user_id=?",id);}
    @PutMapping("/me/preferences") public Map<String,Object> savePreferences(Authentication auth,@Valid @RequestBody PreferencesRequest body){
        try{ZoneId.of(body.timezone());}catch(Exception e){throw ApiErrors.badRequest("VALIDATION","Timezone must be a valid IANA timezone");}
        UUID id=id(auth);
        db.update("UPDATE user_preferences SET timezone=?,daily_limit=?,target_retention=?,ai_consent_at=CASE WHEN ? THEN coalesce(ai_consent_at,now()) ELSE NULL END,updated_at=now() WHERE user_id=?",body.timezone(),body.dailyLimit(),body.targetRetention(),body.aiConsent(),id);
        return preferences(auth);
    }
    @PostMapping("/me/password") @Transactional public ResponseEntity<Void> password(Authentication auth,@Valid @RequestBody PasswordChange body){
        UUID id=id(auth);String hash=db.queryForObject("SELECT password_hash FROM users WHERE id=?",String.class,id);if(!passwords.matches(body.current(),hash))throw new AuthException(403,"Current password is incorrect");db.update("UPDATE users SET password_hash=?,updated_at=now() WHERE id=?",passwords.encode(body.next()),id);db.update("UPDATE refresh_tokens SET revoked_at=now() WHERE user_id=? AND revoked_at IS NULL",id);return ResponseEntity.noContent().build();
    }
    @GetMapping("/me/export") public Map<String,Object> export(Authentication auth){UUID id=id(auth);return Map.of("profile",me(auth),"preferences",preferences(auth),"problems",db.queryForList("SELECT up.id user_problem_id,p.title,p.url,p.difficulty,up.status,up.notes FROM user_problems up JOIN problems p ON p.id=up.problem_id WHERE up.user_id=? ORDER BY p.title",id),"attempts",db.queryForList("SELECT user_problem_id,attempted_at,outcome,minutes,hints_used,confidence,language,code,approach,stuck_note FROM attempts WHERE user_id=? ORDER BY attempted_at",id),"reviews",db.queryForList("SELECT card_id,rating,reviewed_at,minutes,elapsed_days,scheduled_days,was_due FROM revision_logs WHERE user_id=? ORDER BY reviewed_at",id));}
    @DeleteMapping("/me") @Transactional public ResponseEntity<Void> delete(Authentication auth,@Valid @RequestBody DeleteRequest body){UUID id=id(auth);String hash=db.queryForObject("SELECT password_hash FROM users WHERE id=?",String.class,id);if(!passwords.matches(body.password(),hash))throw new AuthException(403,"Password is incorrect");db.update("DELETE FROM users WHERE id=?",id);return ResponseEntity.noContent().build();}
    private static UUID id(Authentication auth){try{return UUID.fromString(auth.getName());}catch(Exception e){throw ApiErrors.notFound();}}
}
