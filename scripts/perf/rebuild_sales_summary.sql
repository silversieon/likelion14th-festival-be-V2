-- ADR-0006 / LLD-0008 7.2, ADR-0007 / LLD-0009 7.2: 매출 사전 집계 테이블 재집계
-- 언제 실행하나:
--   1) LOAD DATA 등 애플리케이션을 거치지 않고 주문을 적재한 직후 (LLD-0006 적재 절차의 마지막 단계)
--   2) 집계 테이블과 원본이 어긋났다고 의심될 때 (아래 검증 쿼리로 확인)
-- 실행: docker exec -i mysql mysql -uroot -p1234 festival2 < scripts/perf/rebuild_sales_summary.sql
-- 주의: 실행 중 들어온 주문 완료는 반영이 누락될 수 있으므로 축제 운영 시간 외에 실행한다.

START TRANSACTION;

DELETE FROM booth_sales_summary;
DELETE FROM menu_sales_summary;
DELETE FROM hourly_sales_summary;

INSERT INTO booth_sales_summary (booth_id, total_sales, order_count, total_quantity)
SELECT bm.booth_id,
       SUM(oi.total_order_item_price),
       COUNT(DISTINCT oi.order_id),
       SUM(oi.quantity)
FROM order_items oi
         JOIN orders o ON o.id = oi.order_id
         JOIN booth_menu bm ON bm.id = oi.booth_menu_id
WHERE o.order_status = 'COMPLETED'
GROUP BY bm.booth_id;

INSERT INTO menu_sales_summary (booth_menu_id, quantity, sales)
SELECT oi.booth_menu_id,
       SUM(oi.quantity),
       SUM(oi.total_order_item_price)
FROM order_items oi
         JOIN orders o ON o.id = oi.order_id
WHERE o.order_status = 'COMPLETED'
  AND oi.booth_menu_id IS NOT NULL
GROUP BY oi.booth_menu_id;

INSERT INTO hourly_sales_summary (sales_hour, total_sales, order_count)
SELECT DATE_FORMAT(completed_at, '%Y-%m-%d %H:00:00'),
       SUM(total_order_price),
       COUNT(*)
FROM orders
WHERE order_status = 'COMPLETED'
  AND completed_at IS NOT NULL
GROUP BY DATE_FORMAT(completed_at, '%Y-%m-%d %H:00:00');

COMMIT;

-- 검증: 원본 집계와 다른 행 수 (둘 다 0이어야 한다)
SELECT COUNT(*) AS booth_mismatch
FROM (SELECT bm.booth_id, SUM(oi.total_order_item_price) AS s, COUNT(DISTINCT oi.order_id) AS c, SUM(oi.quantity) AS q
      FROM order_items oi JOIN orders o ON o.id = oi.order_id JOIN booth_menu bm ON bm.id = oi.booth_menu_id
      WHERE o.order_status = 'COMPLETED' GROUP BY bm.booth_id) src
         LEFT JOIN booth_sales_summary bs ON bs.booth_id = src.booth_id
WHERE bs.booth_id IS NULL OR bs.total_sales <> src.s OR bs.order_count <> src.c OR bs.total_quantity <> src.q;

SELECT COUNT(*) AS menu_mismatch
FROM (SELECT oi.booth_menu_id, SUM(oi.quantity) AS q, SUM(oi.total_order_item_price) AS s
      FROM order_items oi JOIN orders o ON o.id = oi.order_id
      WHERE o.order_status = 'COMPLETED' GROUP BY oi.booth_menu_id) src
         LEFT JOIN menu_sales_summary ms ON ms.booth_menu_id = src.booth_menu_id
WHERE ms.booth_menu_id IS NULL OR ms.quantity <> src.q OR ms.sales <> src.s;

SELECT COUNT(*) AS hourly_mismatch
FROM (SELECT DATE_FORMAT(completed_at, '%Y-%m-%d %H:00:00') AS h, SUM(total_order_price) AS s, COUNT(*) AS c
      FROM orders WHERE order_status = 'COMPLETED' AND completed_at IS NOT NULL GROUP BY h) src
         LEFT JOIN hourly_sales_summary hs ON hs.sales_hour = src.h
WHERE hs.sales_hour IS NULL OR hs.total_sales <> src.s OR hs.order_count <> src.c;
