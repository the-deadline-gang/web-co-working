package com.cosync.booking.client;

import java.time.Duration;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

import com.cosync.booking.dto.user.UserSummary;
import com.cosync.booking.common.ApiException;
import com.cosync.booking.common.IdentityUnavailableException;

@Component
public class IdentityClient {
    private static final Logger log = LoggerFactory.getLogger(IdentityClient.class);

    private final RestClient identity;

    public IdentityClient(@Value("${app.identity.url}") String baseUrl,
                          @Value("${app.internal.token}") String internalToken) {
        SimpleClientHttpRequestFactory timeouts = new SimpleClientHttpRequestFactory();
        timeouts.setConnectTimeout(Duration.ofSeconds(2));
        timeouts.setReadTimeout(Duration.ofSeconds(3));
        this.identity = RestClient.builder()
                        .baseUrl(baseUrl)
                        .requestFactory(timeouts)
                        .defaultHeader("X-Internal-Token", internalToken)
                        .build();
      
    }

   public Map<Long, UserSummary> findUsers(Collection<Long> ids) {
    
        if(ids.isEmpty()){
            return Map.of();
        }
        String distinctIds =ids.stream().distinct()
                                        .map(id -> String.valueOf(id))
                                        .collect(Collectors.joining(","));
        try {
            UserSummary[] result = identity.get().uri(b -> b.path("/internal/users")
                          .queryParam("ids", distinctIds)
                          .build())
                          .retrieve().body(UserSummary[].class);
            if (result == null) {
                return Map.of();
            }
            return Arrays.stream(result).collect(Collectors.toMap(UserSummary::userId, u -> u));
        
        } catch (RestClientException e) {
            log.error("ดึงข้อมูลผู้ใช้ {} จาก identity ไม่สำเร็จ", distinctIds, e);
            throw new IdentityUnavailableException();
        }
   }

   public UserSummary findByEmail(String email){
        
        try {
            UserSummary result = identity.get().uri(b -> b.path("/internal/users/by-email")
                          .queryParam("email", email)
                          .build())
                          .retrieve().body(UserSummary.class);

            if (result == null) {                           
                throw new IdentityUnavailableException();
            }
            return result;
        
        } catch (HttpClientErrorException.NotFound e) {
            throw new ApiException(HttpStatus.NOT_FOUND, "USER_NOT_FOUND", "ไม่พบผู้ใช้");
        } catch (RestClientException e) {
            log.error("ดึงข้อมูลผู้ใช้ {} จาก identity ไม่สำเร็จ", email, e);
            throw new IdentityUnavailableException();
        }

   }

}
