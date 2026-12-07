SELECT r.source_region_code, a.item_id, a.price_date,
       m.market_code_status, m.market_code, m.source_market_name
FROM price_daily_actual a
JOIN price_region r ON r.id = a.region_id
JOIN price_daily_actual_market l ON l.daily_actual_id = a.id
JOIN price_source_market m ON m.id = l.source_market_id
ORDER BY 1, 2, 3, 4, 5, 6
