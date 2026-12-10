package com.recallcode.auth;

import org.springframework.http.HttpStatus;
import com.recallcode.common.ApiErrors.ApiException;

public class AuthException extends ApiException {
    public AuthException(int status,String message) { super(HttpStatus.valueOf(status),"AUTH",message); }
}
