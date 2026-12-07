SELECT r.source_region_code, a.item_id, a.price_date, a.status, a.price,
       a.valid_market_count, a.missing_market_count, a.calc_rule_version
FROM price_daily_actual a
JOIN price_region r ON r.id = a.region_id
ORDER BY 1, 2, 3
