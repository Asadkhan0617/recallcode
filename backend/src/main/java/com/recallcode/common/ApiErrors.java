package com.recallcode.common;

import java.util.Map;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public class ApiErrors {
    private ApiErrors() {}
    public static class ApiException extends RuntimeException {
        private final HttpStatus status;
        private final String code;
        public ApiException(HttpStatus status,String code,String message) { super(message); this.status=status; this.code=code; }
        public HttpStatus status(){return status;} public String code(){return code;}
    }
    public static ApiException badRequest(String code,String message){return new ApiException(HttpStatus.BAD_REQUEST,code,message);}
    public static ApiException notFound(){return new ApiException(HttpStatus.NOT_FOUND,"NOT_FOUND","The requested resource was not found");}

    @RestControllerAdvice
    public static class Handler {
        private static final Logger log = LoggerFactory.getLogger(Handler.class);
        @ExceptionHandler(ApiException.class) ResponseEntity<ProblemDetail> api(ApiException e) {
            ProblemDetail p=ProblemDetail.forStatusAndDetail(e.status(),e.getMessage()); p.setTitle(e.status().getReasonPhrase()); p.setProperty("code",e.code()); return ResponseEntity.status(e.status()).body(p);
        }
        @ExceptionHandler(MethodArgumentNotValidException.class) ResponseEntity<ProblemDetail> validation(MethodArgumentNotValidException e) {
            ProblemDetail p=ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST,"One or more fields are invalid"); p.setTitle("Validation failed"); p.setProperty("code","VALIDATION");
            p.setProperty("errors",e.getBindingResult().getFieldErrors().stream().map(error->Map.of("field",error.getField(),"message","invalid")).toList()); return ResponseEntity.badRequest().body(p);
        }
        @ExceptionHandler(DuplicateKeyException.class) ResponseEntity<ProblemDetail> duplicate() {
            ProblemDetail p=ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT,"This item already exists"); p.setTitle("Conflict"); p.setProperty("code","DUPLICATE"); return ResponseEntity.status(HttpStatus.CONFLICT).body(p);
        }
        @ExceptionHandler(Exception.class) ResponseEntity<ProblemDetail> other(Exception e) {
            log.error("Unhandled API exception", e);
            ProblemDetail p=ProblemDetail.forStatusAndDetail(HttpStatus.INTERNAL_SERVER_ERROR,"The request could not be completed"); p.setTitle("Internal Server Error"); p.setProperty("code","INTERNAL"); return ResponseEntity.internalServerError().body(p);
        }
        // Never include exception detail or stack traces in client responses.
    }
}
