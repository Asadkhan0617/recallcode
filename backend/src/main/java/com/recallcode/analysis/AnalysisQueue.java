package com.recallcode.analysis;

import java.util.UUID;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

@Repository
public class AnalysisQueue {
    private final JdbcTemplate db;
    public AnalysisQueue(JdbcTemplate db){this.db=db;}
    @Transactional public AnalysisJob claim(){
        List<ExpiredJob> expired=db.query("UPDATE ai_analyses SET status=CASE WHEN retries<1 THEN 'PENDING' ELSE 'FAILED' END,error_code=CASE WHEN retries<1 THEN NULL ELSE 'WORKER_TIMEOUT' END,started_at=NULL,retries=retries+1,completed_at=CASE WHEN retries>=1 THEN now() ELSE completed_at END WHERE status='RUNNING' AND started_at<now()-interval '2 minutes' RETURNING id,user_id,usage_date,global_usage_date,status",(rs,n)->new ExpiredJob(rs.getObject("id",UUID.class),rs.getObject("user_id",UUID.class),rs.getDate("usage_date").toLocalDate(),rs.getDate("global_usage_date").toLocalDate(),rs.getString("status")));
        for(ExpiredJob job:expired)if("FAILED".equals(job.status()))refund(job.userId(),job.usageDate(),job.globalDate());
        var rows=db.query("SELECT id,attempt_id,user_id FROM ai_analyses WHERE status='PENDING' ORDER BY created_at LIMIT 1 FOR UPDATE SKIP LOCKED",(rs,n)->new AnalysisJob(rs.getObject("id",UUID.class),rs.getObject("attempt_id",UUID.class),rs.getObject("user_id",UUID.class),null,null,null,null));
        if(rows.isEmpty())return null;AnalysisJob row=rows.getFirst();
        var content=db.query("SELECT a.code,a.approach,a.stuck_note,p.title,p.difficulty,p.summary FROM attempts a JOIN user_problems up ON up.id=a.user_problem_id JOIN problems p ON p.id=up.problem_id WHERE a.id=? AND a.user_id=?",(rs,n)->new AnalysisJob(row.id(),row.attemptId(),row.userId(),rs.getString("code"),rs.getString("approach"),rs.getString("stuck_note"),rs.getString("title")+" | "+rs.getString("difficulty")+" | "+(rs.getString("summary")==null?"":rs.getString("summary"))),row.attemptId(),row.userId());
        if(content.isEmpty()){db.update("UPDATE ai_analyses SET status='FAILED',error_code='ATTEMPT_MISSING',completed_at=now() WHERE id=?",row.id());return null;}
        db.update("UPDATE ai_analyses SET status='RUNNING',started_at=now() WHERE id=?",row.id());return content.getFirst();
    }
    @Transactional public void succeed(AnalysisJob job,AnalysisWorker.AnalysisResult result,String json,int latencyMs){
        db.update("UPDATE ai_analyses SET status='SUCCEEDED',verdict=?,result=?::jsonb,latency_ms=?,completed_at=now(),error_code=NULL WHERE id=?",result.verdict(),json,latencyMs,job.id());
        if(result.mistakes()!=null)for(var m:result.mistakes()){
            String counter=m.counterexample()==null?null:"{\"input\":"+AnalysisWorker.q(m.counterexample().input())+",\"expected\":"+AnalysisWorker.q(m.counterexample().expected())+",\"actual\":"+AnalysisWorker.q(m.counterexample().actual())+"}";
            db.update("INSERT INTO analysis_mistakes(analysis_id,category_code,source,severity,line_start,line_end,explanation,counterexample,hint,confidence) VALUES (?,?,'AI',?,?,?,?,?::jsonb,?,?)",job.id(),m.category(),m.severity(),m.lineStart(),m.lineEnd(),m.explanation(),counter,m.hint(),m.confidence());
        }
    }
    @Transactional public void fail(UUID id,String code){
        var rows=db.query("UPDATE ai_analyses SET status='FAILED',error_code=?,completed_at=now() WHERE id=? AND status='RUNNING' RETURNING user_id,usage_date,global_usage_date",(rs,n)->new Usage(rs.getObject("user_id",UUID.class),rs.getDate("usage_date").toLocalDate(),rs.getDate("global_usage_date").toLocalDate()),code,id);
        if(!rows.isEmpty())refund(rows.getFirst().userId(),rows.getFirst().usageDate(),rows.getFirst().globalDate());
    }
    private void refund(UUID user,java.time.LocalDate userDate,java.time.LocalDate globalDate){
        db.update("UPDATE ai_daily_usage SET reserved_count=greatest(0,reserved_count-1) WHERE user_id=? AND usage_date=?",user,userDate);
        db.update("UPDATE ai_global_daily_usage SET reserved_count=greatest(0,reserved_count-1) WHERE usage_date=?",globalDate);
    }
    public record AnalysisJob(UUID id,UUID attemptId,UUID userId,String code,String approach,String stuckNote,String problemContext){}
    private record Usage(UUID userId,java.time.LocalDate usageDate,java.time.LocalDate globalDate){}
    private record ExpiredJob(UUID id,UUID userId,java.time.LocalDate usageDate,java.time.LocalDate globalDate,String status){}
}
