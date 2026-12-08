package com.strangerspace.matchmaking;

import java.util.ArrayList;
import java.util.List;
import org.springframework.data.redis.core.script.DefaultRedisScript;

public final class MatchClaimScript {

    static final DefaultRedisScript<List> SCRIPT = new DefaultRedisScript<>();

    static {
        SCRIPT.setResultType(List.class);
        SCRIPT.setScriptText("""
                local ttl = tonumber(ARGV[1])
                local token = ARGV[2]
                local count = tonumber(ARGV[3])
                local locked = {}
                for i = 1, count do
                  local id = ARGV[3 + i]
                  local key = 'guest:active:' .. id
                  local ok = redis.call('SET', key, token, 'NX', 'EX', ttl)
                  if ok then
                    table.insert(locked, id)
                  else
                    if redis.call('GET', key) == token then
                      table.insert(locked, id)
                    end
                  end
                end
                if #locked < count then
                  for _, id in ipairs(locked) do
                    local key = 'guest:active:' .. id
                    if redis.call('GET', key) == token then
                      redis.call('DEL', key)
                    end
                  end
                  return {}
                end
                return locked
                """);
    }

    private MatchClaimScript() {
    }

    public static List<String> args(long ttlSeconds, String token, List<String> guestIds) {
        List<String> args = new ArrayList<>();
        args.add(Long.toString(ttlSeconds));
        args.add(token);
        args.add(Integer.toString(guestIds.size()));
        args.addAll(guestIds);
        return args;
    }
}
