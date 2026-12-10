package com.recallcode.notification;

import com.recallcode.auth.AuthController;
import com.recallcode.common.ApiErrors;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseCookie;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/notifications")
public class NotificationController {
    private static final SecureRandom RANDOM=new SecureRandom();
    private final JdbcTemplate db;private final boolean cookieSecure;
    public NotificationController(JdbcTemplate db,@Value("${app.cookie-secure:false}") boolean cookieSecure){this.db=db;this.cookieSecure=cookieSecure;}
    public record PreferencesRequest(boolean emailEnabled,@Min(0) @Max(23) int sendHour){}
    public record UnsubscribeRequest(String token){}

    @GetMapping("/preferences") public Map<String,Object> get(Authentication auth){return db.queryForMap("SELECT email_enabled \"emailEnabled\",false \"telegramEnabled\",send_hour \"sendHour\" FROM notification_preferences WHERE user_id=?",uid(auth));}
    @PutMapping("/preferences") public Map<String,Object> put(Authentication auth,@Valid @RequestBody PreferencesRequest body){db.update("UPDATE notification_preferences SET email_enabled=?,send_hour=? WHERE user_id=?",body.emailEnabled(),body.sendHour(),uid(auth));return get(auth);}
    @PostMapping("/unsubscribe") public ResponseEntity<Void> unsubscribe(@RequestBody UnsubscribeRequest body){
        if(body.token()==null||body.token().length()>256)throw ApiErrors.badRequest("TOKEN","Unsubscribe link is invalid");String hash=sha(body.token());
        int changed=db.update("UPDATE notification_unsubscribe_tokens SET used_at=now() WHERE token_hash=? AND used_at IS NULL AND expires_at>now()",hash);
        if(changed==0)throw ApiErrors.badRequest("TOKEN","Unsubscribe link is invalid or expired");
        db.update("UPDATE notification_preferences SET email_enabled=false WHERE user_id=(SELECT user_id FROM notification_unsubscribe_tokens WHERE token_hash=?)",hash);
        return ResponseEntity.noContent().build();
    }
    @GetMapping("/deliveries") public List<Map<String,Object>> deliveries(Authentication auth){return db.queryForList("SELECT channel,status,local_date \"date\",created_at FROM notifications WHERE user_id=? ORDER BY created_at DESC LIMIT 100",uid(auth));}
    private static UUID uid(Authentication a){try{return UUID.fromString(a.getName());}catch(Exception e){throw ApiErrors.notFound();}}
    static String sha(String v){try{return java.util.HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(v.getBytes(StandardCharsets.UTF_8)));}catch(Exception e){throw new IllegalStateException(e);}}
    static String token(){byte[] b=new byte[32];RANDOM.nextBytes(b);return Base64.getUrlEncoder().withoutPadding().encodeToString(b);}
}
