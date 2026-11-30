# LLD-0009: 시간 단위 매출 사전 집계와 총계·일별·시간대별 조회 전환

| 항목 | 내용 |
|---|---|
| 상태 | 구현 완료 |
| 작성일 | 2026-11-30 |
| 작성자 | 코딩 에이전트 (Claude) |
| 관련 이슈 | [#25](https://github.com/silversieon/likelion14th-festival-be-V2/issues/25) |
| 관련 ADR | [ADR-0007](../adr/ADR-0007-statistics-hourly-sales-pre-aggregation.md) — 옵션 2 승인 (2026-11-30), 범위에 총 판매 요약 포함 |
| 작업 갈래 | ③ 성능 개선 |
| 관련 도메인 | statistics(조회·집계 갱신), order(상태 변경에서 호출) |

## 1. 개요 및 범위

[LLD-0008](LLD-0008-statistics-sales-summary-tables.md)에서 부스·메뉴 순위를 사전 집계로 옮겼다. 이번에는 남은 **매출 총계·일별·시간대별** 세 API도 사전 집계 테이블에서 읽게 한다. 이 세 API는 요청마다 완료 주문 75만 건을 다시 더하고 있다.

- 범위
  - 신규 테이블 `hourly_sales_summary` (V23, 백필 포함)
  - `SalesSummaryService.applyStatusChange` 확장: 완료되면 그 주문의 **완료 시각 버킷**에 금액과 건수를 더하고, 완료가 취소되면 같은 버킷에서 뺀다
  - `StatisticsRepository.findSalesSummary` / `findDailySales` / `findHourlySales`의 SQL을 집계 테이블 기반으로 바꾼다
  - 재집계 스크립트에 시간 버킷 재집계와 검증을 추가한다
- 범위 밖: API 계약 변경 (없음)

### 현재 상태 (Before)

| 쿼리 | 구조 | 100만 건 실측 |
|---|---|---|
| 총계 | `orders` 전체 스캔 → COMPLETED 75만 건 `COUNT`·`SUM` | 0.20 s (p95 254 ms) |
| 일별 | 같은 스캔 + `completed_at` 범위 → `GROUP BY DATE` | 0.40 s (p95 7,914 ms, 실패 14.4%) |
| 시간대별 | 같은 스캔 + `HOUR ≥ 11` → `GROUP BY HOUR` | 0.40 s (p95 7,713 ms, 실패 7.8%) |

## 2. 데이터 모델

### 2.1 대상 엔티티

JPA 엔티티는 만들지 않는다. LLD-0008과 같이 네이티브 SQL로만 증감·조회한다.

### 2.2 필드 / 컬럼 정의

`hourly_sales_summary`: 시 단위 완료 매출

| 컬럼 | 타입 | 제약 | 의미 |
|---|---|---|---|
| `sales_hour` | DATETIME | PK | 완료 시각을 시 단위로 내린 값 (예: `2026-05-13 19:37:12` → `2026-05-13 19:00:00`) |
| `total_sales` | BIGINT | NOT NULL DEFAULT 0 | 그 시에 완료된 주문의 `orders.total_order_price` 합 |
| `order_count` | BIGINT | NOT NULL DEFAULT 0 | 그 시에 완료된 주문 수 |

총계·일별·시간대별 기존 쿼리는 모두 **`orders.total_order_price`** 를 더한다. 부스 집계처럼 `order_items` 금액을 쓰지 않는다. 같은 컬럼을 집계해야 결과가 같다.

### 2.3 비즈니스 규칙 / 불변식

- **R1** 테이블 값은 언제나 `SELECT DATE_FORMAT(completed_at,'%Y-%m-%d %H:00:00'), SUM(total_order_price), COUNT(*) FROM orders WHERE order_status='COMPLETED' GROUP BY 1`과 같다.
- **R2** 증감 시점은 LLD-0008 R2와 같다. 완료가 되면 +1배, 완료가 풀리면 −1배를 반영하고, 그 외 전이에는 아무것도 하지 않는다.
- **R3** 버킷은 **엔티티의 `completedAt`** 으로 정한다.
  - 완료 시점에는 `changeOrderStatus`가 새 `completedAt`을 넣은 뒤 호출되므로 새 버킷에 더한다.
  - 완료 취소(`COMPLETED → COOKING`) 시점에는 엔티티가 `completedAt`을 지우지 않으므로 **원래 완료 시각** 버킷에서 뺀다.
  - 다시 완료하면 새 시각 버킷에 더한다.
- **R4** `completedAt`이 null이면 시간 버킷 증감을 건너뛴다(방어 코드). 부스·메뉴 집계는 그대로 한다.
- **R5** 증감은 DB 원자 연산(`col = col + ?`)으로만 한다.
- **R6** 응답 규칙은 바꾸지 않는다. 일별은 주문 없는 날을 0으로 채우고(서비스), 시간대별은 11~23시 13개 구간을 내며 11시 이전을 제외한다(쿼리 + 서비스).

### 2.4 이벤트

해당 없음 (LLD-0008과 같음).

## 3. 클래스 / 시그니처 정의

### 3.2 Service

```java
public interface SalesSummaryService {
  /**
   * 완료 여부가 바뀌면 부스·메뉴 집계(LLD-0008)와 시간 버킷 집계(LLD-0009)를 함께 증감한다.
   * completedAt·totalOrderPrice는 엔티티 값을 그대로 넘긴다 (flush 전 orders 행을 SQL로 다시 읽지 않는다).
   */
  void applyStatusChange(
      Long orderId, LocalDateTime completedAt, Integer totalOrderPrice,
      OrderStatus previousStatus, OrderStatus newStatus);
}
```

- `SalesSummaryServiceImpl`: 부스 → 메뉴 → 시간 버킷 순으로 호출한다. 시간 버킷은 `completedAt.truncatedTo(ChronoUnit.HOURS)`로 정한다.
- `OrderServiceImpl.updateOrderStatus`: `salesSummaryService.applyStatusChange(orderId, order.getCompletedAt(), order.getTotalOrderPrice(), previousStatus, newOrderStatus)`로 바꾼다.
- `StatisticsServiceImpl.getSalesSummary`: 리포지토리의 `SalesSummaryRow`(프로젝션)를 `SalesSummaryResponse`로 바꾼다.

### 3.3 Repository

```java
// SalesSummaryRepository
@Modifying @Query(nativeQuery = true, value = """
  INSERT INTO hourly_sales_summary (sales_hour, total_sales, order_count)
  VALUES (:salesHour, :sign * :totalOrderPrice, :sign)
  ON DUPLICATE KEY UPDATE total_sales = hourly_sales_summary.total_sales + VALUES(total_sales),
                          order_count = hourly_sales_summary.order_count + VALUES(order_count)""")
int applyHourlySales(LocalDateTime salesHour, long totalOrderPrice, int sign);

// StatisticsRepository — 시그니처 유지, 총계만 반환형 변경
SalesSummaryRow findSalesSummary();          // 프로젝션 (totalOrders, totalSales)
List<DailySalesRow> findDailySales(LocalDateTime startAt, LocalDateTime endAt);
List<HourlySalesRow> findHourlySales(LocalDateTime startAt, LocalDateTime endAt);
```

### 3.5 DTO

`repository/projection/SalesSummaryRow` (신규): `Long getTotalOrders()`, `Long getTotalSales()`. 응답 DTO는 바뀌지 않는다.

## 4. 패키지 / 클래스 구조

```
domain/statistics/repository/SalesSummaryRepository.java        (applyHourlySales 추가)
domain/statistics/repository/StatisticsRepository.java          (SQL 3개 교체)
domain/statistics/repository/projection/SalesSummaryRow.java    (신규)
domain/statistics/service/SalesSummaryService(Impl).java        (시그니처 확장)
domain/statistics/service/StatisticsServiceImpl.java            (총계 매핑)
domain/order/service/OrderServiceImpl.java                      (호출 인자 변경)
db/migration/V23__create_hourly_sales_summary.sql
scripts/perf/rebuild_sales_summary.sql                          (시간 버킷 추가)
```

## 5. 시퀀스 흐름

```
PATCH /api/orders/{id}/status (COOKING → COMPLETED)
 └ updateOrderStatus @Transactional
    ├ order.changeOrderStatus(COMPLETED)        → completedAt = now
    ├ applyStatusChange(id, completedAt, total, COOKING, COMPLETED)
    │   ├ applyBoothSales(id, +1) → applyMenuSales(id, +1)       (LLD-0008)
    │   └ applyHourlySales(truncate(completedAt), total, +1)      (신규)
    └ COMMIT

GET /api/statistics/sales/daily?startDate&endDate
 └ hourly_sales_summary range [start 00:00, end+1 00:00) → GROUP BY DATE (수백 행)
```

## 6. API 명세

변경 없음. `docs/api-spec/statistics.md` 1~3번 API의 계약을 그대로 유지한다.

## 7. 영속성 / 스키마 변경

### 7.1 마이그레이션

`V23__create_hourly_sales_summary.sql`

```sql
CREATE TABLE hourly_sales_summary (
    sales_hour  DATETIME NOT NULL,
    total_sales BIGINT   NOT NULL DEFAULT 0,
    order_count BIGINT   NOT NULL DEFAULT 0,
    PRIMARY KEY (sales_hour)
);
INSERT INTO hourly_sales_summary (sales_hour, total_sales, order_count)
SELECT DATE_FORMAT(completed_at, '%Y-%m-%d %H:00:00'), SUM(total_order_price), COUNT(*)
FROM orders WHERE order_status = 'COMPLETED' AND completed_at IS NOT NULL
GROUP BY DATE_FORMAT(completed_at, '%Y-%m-%d %H:00:00');
```

PK(`sales_hour`)가 곧 범위 조회 인덱스다. 다른 인덱스는 추가하지 않는다.

### 7.2 백필 / 롤백

- 백필은 V23 안에서 한다. 100만 건 기준 프로토타입에서 약 1초 걸렸다.
- `rebuild_sales_summary.sql`: 시간 버킷 `DELETE` + 같은 백필 + 검증 쿼리(`hourly_mismatch`)를 추가한다.
- 롤백: SQL 3개를 원복하고, `DROP TABLE hourly_sales_summary`를 새 마이그레이션으로 추가한다.

### 7.3 ERD 갱신

- [x] `erd-0002` 3.6·5.1·1.1에 `hourly_sales_summary`와 V23을 추가한다

## 8. 인덱스 / 쿼리 설계

### 8.1 대상 쿼리

```sql
-- 총계
SELECT COALESCE(SUM(order_count), 0) AS totalOrders, COALESCE(SUM(total_sales), 0) AS totalSales
FROM hourly_sales_summary

-- 일별
SELECT DATE(sales_hour) AS salesDate, SUM(total_sales) AS totalSales, SUM(order_count) AS orderCount
FROM hourly_sales_summary
WHERE sales_hour >= :startAt AND sales_hour < :endAt
GROUP BY DATE(sales_hour) ORDER BY salesDate

-- 시간대별 (startAt·endAt이 null이면 전체 기간)
SELECT HOUR(sales_hour) AS salesHour, SUM(total_sales) AS totalSales, SUM(order_count) AS orderCount
FROM hourly_sales_summary
WHERE HOUR(sales_hour) >= 11
  AND (:startAt IS NULL OR sales_hour >= :startAt)
  AND (:endAt IS NULL OR sales_hour < :endAt)
GROUP BY HOUR(sales_hour) ORDER BY salesHour
```

경계가 맞는 이유: 서비스가 넘기는 `startAt`·`endAt`은 항상 자정이다. 따라서 "완료 시각 ∈ [start, end)"와 "시 버킷 ∈ [start, end)"는 같은 주문 집합을 고른다.

### 8.2 실행 계획 비교

| 쿼리 | Before | After (프로토타입) |
|---|---|---|
| 총계 | orders 1,000,000행 스캔, 0.20 s | 집계 테이블 210행, 0.00 s |
| 일별 | 스캔 → 750,000행 temporary 집계, 0.40 s | PK range 210행, 0.00 s |
| 시간대별 | 같은 스캔, 0.40 s | 210행, 0.00 s |

### 8.3 추가/변경할 인덱스

PK 하나뿐이다. **느려지는 쓰기 경로**는 주문 완료·완료 취소 시 1행 upsert다. 주문 생성과 `orders` 테이블의 인덱스는 바뀌지 않는다.

## 9. 데이터 생성 스펙

해당 없음. LLD-0006 4단계(누적 100만) 데이터를 그대로 쓴다.

## 10. 캐싱 / Read Model

해당 없음. 정합성 지연은 0초다.

## 11. 트랜잭션 / 동시성 / 멱등성

- LLD-0008 11장과 같다. 잠금 순서는 부스 → 메뉴 → 시간 버킷이다.
- 같은 시 버킷 행으로 피크 시간 쓰기가 몰린다(핫 로우). 행 잠금은 커밋까지 유지되며, 수 ms 수준으로 예상한다. 상태 변경 API 응답시간으로 확인한다(13.4).

## 12. 예외 및 에러 정책

신규 에러 없음.

## 13. 테스트 계획

### 13.1 단위 테스트

| # | 대상 | 동작 |
|---|---|---|
| U1 | `SalesSummaryServiceImpl` | 완료되면 부스(+1) → 메뉴(+1) → 시간 버킷(`19:37` → `19:00`, 금액, +1) 순으로 호출한다 |
| U2 | `SalesSummaryServiceImpl` | 완료가 취소되면 넘겨받은(원래) 완료 시각 버킷에서 −1배 반영한다 |
| U3 | `SalesSummaryServiceImpl` | 완료 여부가 바뀌지 않는 전이에서는 아무것도 호출하지 않는다 (기존 테스트 유지) |
| U4 | `SalesSummaryServiceImpl` | `completedAt`이 null이면 시간 버킷만 건너뛴다 |
| U5 | `OrderServiceImpl` | 상태가 바뀌면 엔티티의 `completedAt`·`totalOrderPrice`를 넘긴다 |
| U6 | `StatisticsServiceImpl` | 총계는 프로젝션 값을 응답으로 옮긴다 |

### 13.2 통합 테스트 (Testcontainers)

| # | 대상 | 동작 |
|---|---|---|
| I1 | `SalesSummaryRepository.applyHourlySales` | 같은 시 버킷은 누적되고, −1 반영하면 빠지며, 다른 시는 다른 행이 된다 |
| I2 | 통계 API | 원본 주문 없이 집계 테이블에만 넣은 값이 총계·일별·시간대별에 나타난다 (조회가 집계 테이블을 읽는다는 것을 고정) |
| I3 | 통계 API 회귀 | 기존 `StatisticsApiIntegrationTest` 전부 통과. 완료 픽스처는 시간 버킷까지 반영한다 |

### 13.3 분산 환경 검증

- 3대 동시 기동 시 V23이 1회만 적용되는지 확인한다
- Nginx 경유로 완료·완료 취소를 하면 일별·시간대별에 즉시 반영되는지 확인한다

### 13.4 성능 측정

| 측정 | Before | After |
|---|---|---|
| 쿼리 단독 (총계/일별/시간대별) | 0.20 / 0.40 / 0.40 s | 모두 < 0.01 s (일별 EXPLAIN 0.17 ms) |
| Gatling 일별 / 시간대별 / 총계 p95 | 7,914 / 7,713 / 254 ms (실패 14.4 / 7.8 / 0%) | 15 / 12 / 14 ms (실패 0%) |
| 순위 6개 (회귀) | — | ADR-0007 결과 표 |
| 백필·재집계 정합성 | — | `hourly_mismatch` **0행** (부스·메뉴도 0행) |

13.3 결과: V23은 1회만 적용됐다(app-02). Nginx 경유 완료·완료 취소가 시 버킷과 일별 API에 즉시·정확히 반영됐다 (ADR-0007 "분산 환경 검증").

## 14. 미해결 질문

- 완료 취소 후 `completed_at`이 남는 기존 엔티티 동작은 이번 설계의 전제다(R3). 이 동작을 바꾸려면(취소 시 null로 초기화) 이 LLD도 함께 고쳐야 한다.
