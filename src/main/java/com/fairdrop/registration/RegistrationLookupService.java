package com.fairdrop.registration;

import java.util.*;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
@Service
public class RegistrationLookupService {
    private final JdbcClient db;
    public RegistrationLookupService(JdbcClient db){this.db=db;}
    public Set<Long> registeredAmong(long dropId,Collection<Long> userIds){
        var ids=List.copyOf(userIds);
        var result=new HashSet<Long>();
        for(int i=0;i<ids.size();i+=1000)
            result.addAll(db.sql("SELECT user_id FROM fd_registration WHERE drop_id=:drop AND user_id IN (:ids)")
                .param("drop",dropId).param("ids",ids.subList(i,Math.min(i+1000,ids.size()))).query(Long.class).list());
        return result;
    }
}
