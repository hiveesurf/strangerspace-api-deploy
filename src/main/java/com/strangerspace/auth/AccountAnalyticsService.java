package com.strangerspace.auth;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

@Service
public class AccountAnalyticsService {

    private final JdbcTemplate jdbc;
    private final Clock clock;

    public AccountAnalyticsService(JdbcTemplate jdbc, Clock clock) {
        this.jdbc = jdbc;
        this.clock = clock;
    }

    public Map<String, Object> snapshot() {
        Instant now = clock.instant();
        LocalDate today = LocalDate.ofInstant(now, ZoneOffset.UTC);
        LocalDate from = today.minusDays(29);
        Instant weekAgo = now.minus(7, ChronoUnit.DAYS);
        Instant monthAgo = now.minus(30, ChronoUnit.DAYS);

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("generatedAt", now.toString());
        body.put("timezone", "UTC");
        body.put("totals", totals(weekAgo, monthAgo));
        body.put("byCountry", byCountry());
        body.put("byRegion", byRegion());
        body.put("daily", daily(from, today));
        body.put("retention", retention(today));
        body.put("recentAccounts", recentAccounts());
        return body;
    }

    private Map<String, Object> totals(Instant weekAgo, Instant monthAgo) {
        Long accounts = jdbc.queryForObject("select count(*) from user_accounts", Long.class);
        Long active7 = jdbc.queryForObject(
                "select count(*) from user_accounts where last_login_at >= ?",
                Long.class,
                java.sql.Timestamp.from(weekAgo)
        );
        Long active30 = jdbc.queryForObject(
                "select count(*) from user_accounts where last_login_at >= ?",
                Long.class,
                java.sql.Timestamp.from(monthAgo)
        );
        Long loginsToday = jdbc.queryForObject(
                "select count(distinct user_id) from user_login_events where day = ?",
                Long.class,
                java.sql.Date.valueOf(LocalDate.ofInstant(clock.instant(), ZoneOffset.UTC))
        );
        Long signupsToday = jdbc.queryForObject(
                "select count(*) from user_accounts where created_at::date = ?",
                Long.class,
                java.sql.Date.valueOf(LocalDate.ofInstant(clock.instant(), ZoneOffset.UTC))
        );
        Map<String, Object> totals = new LinkedHashMap<>();
        totals.put("accounts", accounts == null ? 0 : accounts);
        totals.put("activeLast7Days", active7 == null ? 0 : active7);
        totals.put("activeLast30Days", active30 == null ? 0 : active30);
        totals.put("uniqueLoginsToday", loginsToday == null ? 0 : loginsToday);
        totals.put("signupsToday", signupsToday == null ? 0 : signupsToday);
        return totals;
    }

    private List<Map<String, Object>> byCountry() {
        List<Map<String, Object>> rows = jdbc.queryForList(
                """
                select coalesce(nullif(country, ''), 'ZZ') as country,
                       count(*) as accounts,
                       count(*) filter (where last_login_at >= now() - interval '30 days') as active_30d
                from user_accounts
                group by 1
                order by accounts desc
                limit 50
                """
        );
        List<Map<String, Object>> result = new ArrayList<>();
        for (Map<String, Object> row : rows) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("country", String.valueOf(row.get("country")));
            item.put("accounts", ((Number) row.get("accounts")).longValue());
            item.put("active30d", ((Number) row.get("active_30d")).longValue());
            result.add(item);
        }
        return result;
    }

    private List<Map<String, Object>> byRegion() {
        List<Map<String, Object>> rows = jdbc.queryForList(
                """
                select coalesce(nullif(country, ''), 'ZZ') as country,
                       coalesce(nullif(region, ''), 'UNKNOWN') as region,
                       count(*) as accounts
                from user_accounts
                group by 1, 2
                order by accounts desc
                limit 50
                """
        );
        List<Map<String, Object>> result = new ArrayList<>();
        for (Map<String, Object> row : rows) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("country", String.valueOf(row.get("country")));
            item.put("region", String.valueOf(row.get("region")));
            item.put("accounts", ((Number) row.get("accounts")).longValue());
            result.add(item);
        }
        return result;
    }

    private List<Map<String, Object>> daily(LocalDate from, LocalDate to) {
        List<Map<String, Object>> signupRows = jdbc.queryForList(
                """
                select created_at::date as day, count(*) as signups
                from user_accounts
                where created_at::date between ? and ?
                group by 1
                """,
                java.sql.Date.valueOf(from),
                java.sql.Date.valueOf(to)
        );
        Map<LocalDate, Long> signups = new LinkedHashMap<>();
        for (Map<String, Object> row : signupRows) {
            signups.put(((java.sql.Date) row.get("day")).toLocalDate(), ((Number) row.get("signups")).longValue());
        }
        List<Map<String, Object>> loginRows = jdbc.queryForList(
                """
                select day,
                       count(*) as login_events,
                       count(distinct user_id) as unique_logins
                from user_login_events
                where day between ? and ?
                group by 1
                """,
                java.sql.Date.valueOf(from),
                java.sql.Date.valueOf(to)
        );
        Map<LocalDate, long[]> logins = new LinkedHashMap<>();
        for (Map<String, Object> row : loginRows) {
            LocalDate day = ((java.sql.Date) row.get("day")).toLocalDate();
            logins.put(day, new long[]{
                    ((Number) row.get("login_events")).longValue(),
                    ((Number) row.get("unique_logins")).longValue()
            });
        }
        List<Map<String, Object>> series = new ArrayList<>();
        for (LocalDate day = from; !day.isAfter(to); day = day.plusDays(1)) {
            long[] pair = logins.getOrDefault(day, new long[]{0, 0});
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("day", day.toString());
            item.put("signups", signups.getOrDefault(day, 0L));
            item.put("loginEvents", pair[0]);
            item.put("uniqueLogins", pair[1]);
            series.add(item);
        }
        return series;
    }

    private Map<String, Object> retention(LocalDate today) {
        // Cohort: accounts created 8–37 days ago so D7 has elapsed; D1 uses 2–31 days ago.
        LocalDate d1End = today.minusDays(2);
        LocalDate d1Start = today.minusDays(31);
        LocalDate d7End = today.minusDays(8);
        LocalDate d7Start = today.minusDays(37);

        long d1Cohort = countSignupsBetween(d1Start, d1End);
        long d1Returned = countReturned(d1Start, d1End, 1);
        long d7Cohort = countSignupsBetween(d7Start, d7End);
        long d7Returned = countReturned(d7Start, d7End, 7);

        Map<String, Object> retention = new LinkedHashMap<>();
        retention.put("d1Cohort", d1Cohort);
        retention.put("d1Returned", d1Returned);
        retention.put("d1Rate", rate(d1Returned, d1Cohort));
        retention.put("d7Cohort", d7Cohort);
        retention.put("d7Returned", d7Returned);
        retention.put("d7Rate", rate(d7Returned, d7Cohort));
        return retention;
    }

    private long countSignupsBetween(LocalDate start, LocalDate end) {
        Long value = jdbc.queryForObject(
                "select count(*) from user_accounts where created_at::date between ? and ?",
                Long.class,
                java.sql.Date.valueOf(start),
                java.sql.Date.valueOf(end)
        );
        return value == null ? 0 : value;
    }

    private long countReturned(LocalDate start, LocalDate end, int daysLater) {
        Long value = jdbc.queryForObject(
                """
                select count(distinct a.id)
                from user_accounts a
                join user_login_events e on e.user_id = a.id
                where a.created_at::date between ? and ?
                  and e.is_signup = false
                  and e.day = ((a.created_at at time zone 'UTC')::date + (? * interval '1 day'))
                """,
                Long.class,
                java.sql.Date.valueOf(start),
                java.sql.Date.valueOf(end),
                daysLater
        );
        return value == null ? 0 : value;
    }

    private static double rate(long returned, long cohort) {
        if (cohort <= 0) {
            return 0;
        }
        return Math.round((returned * 10000.0) / cohort) / 100.0;
    }

    private List<Map<String, Object>> recentAccounts() {
        List<Map<String, Object>> rows = jdbc.queryForList(
                """
                select id, email, display_name, country, region, city, created_at, last_login_at, login_count
                from user_accounts
                order by created_at desc
                limit 50
                """
        );
        List<Map<String, Object>> result = new ArrayList<>();
        for (Map<String, Object> row : rows) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("id", String.valueOf(row.get("id")));
            item.put("email", row.get("email") == null ? null : String.valueOf(row.get("email")));
            item.put("displayName", row.get("display_name") == null ? null : String.valueOf(row.get("display_name")));
            item.put("country", row.get("country") == null ? "ZZ" : String.valueOf(row.get("country")));
            item.put("region", row.get("region") == null ? null : String.valueOf(row.get("region")));
            item.put("city", row.get("city") == null ? null : String.valueOf(row.get("city")));
            item.put("createdAt", ((java.sql.Timestamp) row.get("created_at")).toInstant().toString());
            item.put("lastLoginAt", ((java.sql.Timestamp) row.get("last_login_at")).toInstant().toString());
            item.put("loginCount", ((Number) row.get("login_count")).longValue());
            result.add(item);
        }
        return result;
    }
}
