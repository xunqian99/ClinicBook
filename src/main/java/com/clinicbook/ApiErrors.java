package com.clinicbook;

import java.util.Map;
import org.springframework.http.ResponseEntity;
import org.springframework.dao.*;
import org.springframework.web.bind.annotation.*;

@RestControllerAdvice
class ApiErrors {
    @ExceptionHandler(Domain.Failure.class)
    ResponseEntity<?> domain(Domain.Failure e){return ResponseEntity.status(e.status).body(Map.of("error",e.getMessage()));}
    @ExceptionHandler(DuplicateKeyException.class)
    ResponseEntity<?> conflict(){return ResponseEntity.status(409).body(Map.of("error","CONFLICT"));}
    @ExceptionHandler({DataAccessException.class,org.redisson.client.RedisException.class,org.springframework.transaction.TransactionException.class})
    ResponseEntity<?> unavailable(){return ResponseEntity.status(503).body(Map.of("error","UNAVAILABLE"));}
}
