package com.recallcode.notification;

import jakarta.mail.MessagingException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/internal/jobs")
public class ReminderJobController {
    private final JdbcTemplate db;private final JavaMailSender mail;private final String secret;private final String origin;private final String from;
    public ReminderJobController(JdbcTemplate db,JavaMailSender mail,@Value("${app.job-secret:}") String secret,@Value("${app.origin}") String origin,@Value("${app.mail-from}") String from){this.db=db;this.mail=mail;this.secret=secret;this.origin=origin;this.from=from;}

    @PostMapping("/reminders") public ResponseEntity<?> run(@RequestHeader(value="X-Job-Secret",required=false) String provided){
        if(secret==null||secret.length()<32) return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).body(Map.of("error","Reminder job secret is not configured"));
        if(provided==null||!MessageDigest.isEqual(secret.getBytes(StandardCharsets.UTF_8),provided.getBytes(StandardCharsets.UTF_8)))return ResponseEntity.status(HttpStatus.FORBIDDEN).body(Map.of("error","Forbidden"));
        List<UserReminder> users=db.query("SELECT u.id,u.email,u.name,np.send_hour,p.timezone FROM users u JOIN notification_preferences np ON np.user_id=u.id JOIN user_preferences p ON p.user_id=u.id WHERE np.email_enabled AND u.email_verified_at IS NOT NULL",(rs,n)->new UserReminder(rs.getObject("id",UUID.class),rs.getString("email"),rs.getString("name"),rs.getInt("send_hour"),rs.getString("timezone")));
        int sent=0,skipped=0,failed=0;
        for(UserReminder user:users){
            ZoneId zone;try{zone=ZoneId.of(user.timezone());}catch(Exception e){skipped++;continue;}
            ZonedDateTime now=ZonedDateTime.now(zone);if(now.getHour()!=user.sendHour()){skipped++;continue;}LocalDate date=now.toLocalDate();Instant end=date.plusDays(1).atStartOfDay(zone).toInstant();
            int due=db.queryForObject("SELECT count(*) FROM revision_cards rc JOIN user_problems up ON up.id=rc.user_problem_id WHERE rc.user_id=? AND rc.due_at<? AND NOT rc.suspended AND up.status='ACTIVE'",Integer.class,user.id(),Timestamp.from(end));
            if(due==0){skipped++;continue;}
            String dedupe=user.id()+":"+date+":EMAIL";
            UUID notification=reserve(user.id(),date,dedupe,due);if(notification==null){skipped++;continue;}
            String raw=NotificationController.token();UUID unsubscribe=UUID.randomUUID();
            db.update("INSERT INTO notification_unsubscribe_tokens(id,user_id,token_hash,expires_at) VALUES (?,?,?,?)",unsubscribe,user.id(),NotificationController.sha(raw),Timestamp.from(Instant.now().plus(365,java.time.temporal.ChronoUnit.DAYS)));
            try{
                SimpleMailMessage msg=new SimpleMailMessage();msg.setFrom(from);msg.setTo(user.email());msg.setSubject(due==1?"One problem is ready to revisit":"Your RecallCode review queue is ready");
                msg.setText("Hi "+safeName(user.name())+",\n\nYou have "+due+" problem"+(due==1?"":"s")+" ready for review. Take a few minutes to recall the approach before revealing your notes.\n\nOpen RecallCode: "+origin+"/\n\nUnsubscribe from reminders: "+origin+"/unsubscribe?token="+raw+"\n");mail.send(msg);
                db.update("UPDATE notifications SET status='SENT' WHERE id=?",notification);log(notification,true,null);sent++;
            }catch(Exception e){db.update("UPDATE notifications SET status='FAILED' WHERE id=?",notification);log(notification,false,e.getClass().getSimpleName());failed++;}
        }
        return ResponseEntity.ok(Map.of("sent",sent,"skipped",skipped,"failed",failed));
    }
    private UUID reserve(UUID user,LocalDate date,String dedupe,int due){
        var rows=db.query("INSERT INTO notifications(user_id,type,channel,local_date,dedupe_key,status,payload) VALUES (?,'DAILY_REVIEW','EMAIL',?,?,'PENDING',jsonb_build_object('dueCount',?)) ON CONFLICT(dedupe_key) DO NOTHING RETURNING id",(rs,n)->rs.getObject(1,UUID.class),user,date,dedupe,due);
        if(!rows.isEmpty())return rows.getFirst();
        var existing=db.query("SELECT id,status FROM notifications WHERE dedupe_key=?",(rs,n)->new Existing(rs.getObject("id",UUID.class),rs.getString("status")),dedupe);
        if(existing.isEmpty()||!"FAILED".equals(existing.getFirst().status()))return null;
        UUID id=existing.getFirst().id();db.update("UPDATE notifications SET status='PENDING',payload=jsonb_build_object('dueCount',?) WHERE id=?",due,id);return id;
    }
    private void log(UUID notification,boolean success,String error){int attempt=db.queryForObject("SELECT coalesce(max(attempt_no),0)+1 FROM notification_delivery_logs WHERE notification_id=?",Integer.class,notification);db.update("INSERT INTO notification_delivery_logs(notification_id,attempt_no,succeeded,error) VALUES (?,?,?,?)",notification,attempt,success,error);}
    private static String safeName(String name){return name==null||name.isBlank()?"there":name.replaceAll("[\\r\\n]"," ").substring(0,Math.min(80,name.length()));}
    private record UserReminder(UUID id,String email,String name,int sendHour,String timezone){}
    private record Existing(UUID id,String status){}
}
