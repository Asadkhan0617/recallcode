package com.recallcode.auth;

import com.recallcode.security.JwtService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import com.recallcode.common.ApiErrors;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Base64;
import java.util.Map;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseCookie;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/auth")
public class AuthController {
    private static final SecureRandom RANDOM = new SecureRandom();
    private final JdbcTemplate db;
    private final PasswordEncoder passwords;
    private final JwtService jwt;
    private final JavaMailSender mail;
    private final String origin;
    private final String mailFrom;
    private final boolean secureCookie;
    private final long refreshDays;

    public AuthController(JdbcTemplate db, PasswordEncoder passwords, JwtService jwt, JavaMailSender mail,
                          @Value("${app.origin}") String origin, @Value("${app.mail-from}") String mailFrom,
                          @Value("${app.cookie-secure:false}") boolean secureCookie,
                          @Value("${app.refresh-ttl-days:30}") long refreshDays) {
        this.db=db; this.passwords=passwords; this.jwt=jwt; this.mail=mail; this.origin=origin;
        this.mailFrom=mailFrom; this.secureCookie=secureCookie; this.refreshDays=refreshDays;
    }

    public record RegisterRequest(@NotBlank @Size(max=80) String name, @NotBlank @Email @Size(max=254) String email,
                                  @NotBlank @Size(min=10,max=72) String password) {}
    public record LoginRequest(@NotBlank @Email String email, @NotBlank String password) {}
    public record TokenRequest(@NotBlank String token) {}
    public record ResetRequest(@NotBlank String token, @NotBlank @Size(min=10,max=72) String password) {}
    public record AccessToken(String accessToken, int expiresIn) {}

    @PostMapping("/register") @Transactional
    public ResponseEntity<Map<String,String>> register(HttpServletRequest request,@Valid @RequestBody RegisterRequest body) {
        String email = body.email().trim().toLowerCase(java.util.Locale.ROOT);
        enforceRateLimit(request,email,"REGISTER",5);
        UUID id = UUID.randomUUID();
        var inserted=db.query("INSERT INTO users(id,email,password_hash,name) VALUES (?,?,?,?) ON CONFLICT DO NOTHING RETURNING id",(rs,n)->rs.getObject(1,UUID.class),id,email,passwords.encode(body.password()),body.name().trim());
        if(inserted.isEmpty()){recordAuthAttempt(request,email,"REGISTER",true);return ResponseEntity.status(201).body(Map.of("message","Check your email"));}
        db.update("INSERT INTO user_preferences(user_id) VALUES (?)",id);
        db.update("INSERT INTO notification_preferences(user_id) VALUES (?)",id);
        String token = randomToken();
        db.update("INSERT INTO email_tokens(user_id,token_hash,purpose,expires_at) VALUES (?,?, 'VERIFY',?)",id,hash(token),Timestamp.from(Instant.now().plus(24,ChronoUnit.HOURS)));
        send(email,"Verify your RecallCode email","Verify your account: " + origin + "/verify?token=" + token);
        recordAuthAttempt(request,email,"REGISTER",true);
        return ResponseEntity.status(201).body(Map.of("message","Check your email"));
    }

    @PostMapping("/verify-email") @Transactional
    public ResponseEntity<Void> verify(@Valid @RequestBody TokenRequest body) {
        UUID userId = consumeEmailToken(body.token(),"VERIFY");
        db.update("UPDATE users SET email_verified_at=now(),updated_at=now() WHERE id=?",userId);
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/login") @Transactional(noRollbackFor=AuthException.class)
    public ResponseEntity<AccessToken> login(HttpServletRequest request,@Valid @RequestBody LoginRequest body) {
        String email=body.email().trim().toLowerCase(java.util.Locale.ROOT);
        enforceRateLimit(request,email,"LOGIN",10);
        var rows=db.query("SELECT id,password_hash,email_verified_at FROM users WHERE lower(email)=?",(rs,n)->new LoginRow(rs.getObject("id",UUID.class),rs.getString("password_hash"),rs.getObject("email_verified_at")),email);
        if(rows.isEmpty() || !passwords.matches(body.password(),rows.getFirst().passwordHash())) {recordAuthAttempt(request,email,"LOGIN",false);throw new AuthException(401,"Invalid email or password");}
        LoginRow row=rows.getFirst();
        if(row.verifiedAt()==null) {recordAuthAttempt(request,email,"LOGIN",false);throw new AuthException(403,"Verify your email before signing in");}
        recordAuthAttempt(request,email,"LOGIN",true);
        UUID family=UUID.randomUUID(); String refresh=randomToken();
        db.update("INSERT INTO refresh_tokens(user_id,token_hash,family_id,expires_at) VALUES (?,?,?,?)",row.id(),hash(refresh),family,Timestamp.from(Instant.now().plus(refreshDays,ChronoUnit.DAYS)));
        return withCookie(new AccessToken(jwt.issue(row.id()),900),refresh);
    }

    @PostMapping("/refresh") @Transactional(noRollbackFor=AuthException.class)
    public ResponseEntity<AccessToken> refresh(HttpServletRequest request) {
        String raw=cookie(request,"refresh_token");
        if(raw==null) throw new AuthException(401,"Refresh session expired");
        String tokenHash=hash(raw);
        var rows=db.query("SELECT id,user_id,family_id,expires_at,revoked_at FROM refresh_tokens WHERE token_hash=? FOR UPDATE",
                (rs,n)->new RefreshRow(rs.getObject("id",UUID.class),rs.getObject("user_id",UUID.class),rs.getObject("family_id",UUID.class),rs.getTimestamp("expires_at").toInstant(),rs.getTimestamp("revoked_at")),tokenHash);
        if(rows.isEmpty()) throw new AuthException(401,"Refresh session expired");
        RefreshRow row=rows.getFirst();
        if(row.revokedAt()!=null) {
            db.update("UPDATE refresh_tokens SET revoked_at=coalesce(revoked_at,now()) WHERE family_id=?",row.familyId());
            throw new AuthException(401,"Refresh session expired");
        }
        if(row.expiresAt().isBefore(Instant.now())) { db.update("UPDATE refresh_tokens SET revoked_at=now() WHERE id=?",row.id()); throw new AuthException(401,"Refresh session expired"); }
        db.update("UPDATE refresh_tokens SET revoked_at=now() WHERE id=?",row.id());
        String next=randomToken();
        db.update("INSERT INTO refresh_tokens(user_id,token_hash,family_id,expires_at) VALUES (?,?,?,?)",row.userId(),hash(next),row.familyId(),Timestamp.from(Instant.now().plus(refreshDays,ChronoUnit.DAYS)));
        return withCookie(new AccessToken(jwt.issue(row.userId()),900),next);
    }

    @PostMapping("/logout") @Transactional
    public ResponseEntity<Void> logout(HttpServletRequest request) {
        String raw=cookie(request,"refresh_token");
        if(raw!=null) db.update("UPDATE refresh_tokens SET revoked_at=coalesce(revoked_at,now()) WHERE token_hash=?",hash(raw));
        return ResponseEntity.noContent().header(HttpHeaders.SET_COOKIE,clearCookie().toString()).build();
    }

    @PostMapping("/forgot-password") @Transactional
    public ResponseEntity<Map<String,String>> forgot(HttpServletRequest request,@RequestBody Map<String,String> body) {
        String email=body.getOrDefault("email","").trim().toLowerCase(java.util.Locale.ROOT);
        enforceRateLimit(request,email,"RESET",5);
        if(email.length()<=254 && email.contains("@")) {
            var users=db.query("SELECT id FROM users WHERE lower(email)=?",(rs,n)->rs.getObject(1,UUID.class),email);
            if(!users.isEmpty()) {
                String token=randomToken(); db.update("INSERT INTO email_tokens(user_id,token_hash,purpose,expires_at) VALUES (?,?, 'RESET',?)",users.getFirst(),hash(token),Timestamp.from(Instant.now().plus(1,ChronoUnit.HOURS)));
                send(email,"Reset your RecallCode password","Reset your password: " + origin + "/reset-password?token=" + token);
            }
        }
        recordAuthAttempt(request,email,"RESET",true);
        return ResponseEntity.accepted().body(Map.of("message","If the account exists, reset instructions are on the way"));
    }

    @PostMapping("/reset-password") @Transactional
    public ResponseEntity<Void> reset(@Valid @RequestBody ResetRequest body) {
        UUID userId=consumeEmailToken(body.token(),"RESET");
        db.update("UPDATE users SET password_hash=?,updated_at=now() WHERE id=?",passwords.encode(body.password()),userId);
        db.update("UPDATE refresh_tokens SET revoked_at=now() WHERE user_id=? AND revoked_at IS NULL",userId);
        return ResponseEntity.noContent().build();
    }

    private UUID consumeEmailToken(String raw,String purpose) {
        var rows=db.query("SELECT id,user_id FROM email_tokens WHERE token_hash=? AND purpose=? AND used_at IS NULL AND expires_at>now() FOR UPDATE",
                (rs,n)->new EmailTokenRow(rs.getObject("id",UUID.class),rs.getObject("user_id",UUID.class)),hash(raw),purpose);
        if(rows.isEmpty()) throw new AuthException(400,"The link is invalid or has expired");
        var row=rows.getFirst(); db.update("UPDATE email_tokens SET used_at=now() WHERE id=?",row.id()); return row.userId();
    }
    private void send(String to,String subject,String body) {
        try { SimpleMailMessage message=new SimpleMailMessage(); message.setFrom(mailFrom); message.setTo(to); message.setSubject(subject); message.setText(body); mail.send(message); }
        catch (RuntimeException e) { throw new AuthException(503,"Email delivery is temporarily unavailable"); }
    }
    private void enforceRateLimit(HttpServletRequest request,String identity,String action,int max){
        String ip=request.getRemoteAddr()==null?"unknown":request.getRemoteAddr();String ipHash=hash(ip);String identityHash=hash(identity);
        Integer ipCount=db.queryForObject("SELECT count(*) FROM auth_attempts WHERE action=? AND ip_hash=? AND created_at>now()-interval '15 minutes'",Integer.class,action,ipHash);
        Integer identityCount=db.queryForObject("SELECT count(*) FROM auth_attempts WHERE action=? AND identity_hash=? AND created_at>now()-interval '15 minutes'",Integer.class,action,identityHash);
        if((ipCount!=null&&ipCount>=max*10)||(identityCount!=null&&identityCount>=max))throw new ApiErrors.ApiException(org.springframework.http.HttpStatus.TOO_MANY_REQUESTS,"RATE_LIMIT","Too many attempts. Try again later.");
    }
    private void recordAuthAttempt(HttpServletRequest request,String identity,String action,boolean success){String ip=request.getRemoteAddr()==null?"unknown":request.getRemoteAddr();db.update("INSERT INTO auth_attempts(ip_hash,identity_hash,action,succeeded) VALUES (?,?,?,?)",hash(ip),hash(identity),action,success);}
    private ResponseEntity<AccessToken> withCookie(AccessToken payload,String refresh) {
        ResponseCookie cookie=ResponseCookie.from("refresh_token",refresh).httpOnly(true).secure(secureCookie).sameSite("Lax").path("/api/v1/auth").maxAge(ChronoUnit.DAYS.getDuration().multipliedBy(refreshDays)).build();
        return ResponseEntity.ok().header(HttpHeaders.SET_COOKIE,cookie.toString()).body(payload);
    }
    private ResponseCookie clearCookie() { return ResponseCookie.from("refresh_token","").httpOnly(true).secure(secureCookie).sameSite("Lax").path("/api/v1/auth").maxAge(0).build(); }
    private static String cookie(HttpServletRequest request,String name) {
        var cookies=request.getCookies(); if(cookies==null) return null;
        for(var cookie:cookies) if(name.equals(cookie.getName())) return cookie.getValue(); return null;
    }
    private static String randomToken() { byte[] bytes=new byte[32]; RANDOM.nextBytes(bytes); return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes); }
    private static String hash(String value) {
        try { byte[] bytes=MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)); return java.util.HexFormat.of().formatHex(bytes); }
        catch(Exception e) { throw new IllegalStateException(e); }
    }
    private record LoginRow(UUID id,String passwordHash,Object verifiedAt) {}
    private record RefreshRow(UUID id,UUID userId,UUID familyId,Instant expiresAt,java.sql.Timestamp revokedAt) {}
    private record EmailTokenRow(UUID id,UUID userId) {}
}
