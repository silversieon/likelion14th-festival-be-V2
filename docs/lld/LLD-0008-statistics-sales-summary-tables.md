# LLD-0008: 통계 매출 사전 집계 테이블 도입과 통계 조회 쿼리 전환

| 항목 | 내용 |
|---|---|
| 상태 | 구현 완료 |
| 작성일 | 2026-11-30 |
| 작성자 | 코딩 에이전트 (Claude) |
| 관련 이슈 | [#22](https://github.com/silversieon/likelion14th-festival-be-V2/issues/22) |
| 관련 ADR | [ADR-0006](../adr/ADR-0006-statistics-sales-pre-aggregation.md) — 옵션 2 승인 (2026-11-30), 범위에 부스별 인기 메뉴 포함 |
| 작업 갈래 | ③ 성능 개선 |
| 관련 도메인 | statistics(조회·집계 갱신), order(상태 변경에서 집계 갱신 호출) |

## 1. 개요 및 범위

주문 10만 건에서 통계 API가 매 요청마다 완료 주문 전체(주문 항목 20만 행)를 다시 집계해 커넥션 풀이 고갈됐다 (ADR-0006 컨텍스트).
이 LLD는 **집계를 "읽을 때"가 아니라 "주문이 완료될 때" 하도록** 바꾼다.

- 범위
  - 신규 테이블 `booth_sales_summary`, `menu_sales_summary` (V22, 기존 데이터 백필 포함)
  - 주문 상태 변경 트랜잭션 안에서 집계 증감 (`COOKING → COMPLETED` +, `COMPLETED → COOKING` −)
  - 통계 조회 4종의 SQL을 집계 테이블 기반으로 교체: 부스 매출 TOP 10, 부스 매출 검색, **부스별 인기 메뉴**, 메뉴 TOP 10(판매량·수익)
  - 대량 적재 후 실행할 재집계 SQL 스크립트
- 범위 밖: 총계·일별·시간대별 매출 (10만 건에서 통과), API 계약 변경 (없음)

### 현재 상태 (Before)

| 쿼리 | 구조 | 10만 건 실측 |
|---|---|---|
| 부스 TOP 10 / 검색 | `orders`(COMPLETED) → `order_items` → `booth_menu` 조인 후 `GROUP BY booth_id`, 전체 부스에 `ROW_NUMBER()` | 0.52 s (Gatling p95 8,490 ms) |
| 메뉴 TOP 10 | `orders` → `order_items` `GROUP BY booth_menu_id` 후 4.2만 메뉴 전부에 `ROW_NUMBER()` | 0.47 s (p95 8,284~8,847 ms) |
| 부스별 인기 메뉴 | 위 메뉴 집계 파생 테이블을 `LEFT JOIN` | p95 408~435 ms |

기존 방식과의 차이: 기존은 단일 MySQL에서 원본 테이블만 읽는 동기 JPA 조회였다. 바뀐 뒤에도 단일 MySQL·동기 조회지만, **원본 대신 미리 합계를 저장해 둔 테이블**(반정규화 — 조회 성능을 위해 계산 결과를 중복 저장하는 것)을 읽는다.

## 2. 데이터 모델 (엔티티 / 테이블)

### 2.1 대상 엔티티

JPA 엔티티는 **만들지 않는다.** 두 테이블은 네이티브 SQL로만 증감·조회하고, 애플리케이션이 행을 객체로 들고 다닐 일이 없다. (`ddl-auto: validate`는 엔티티가 없는 테이블을 검사하지 않는다.)

### 2.2 필드 / 컬럼 정의

`booth_sales_summary` — 부스별 완료 매출

| 컬럼 | 타입 | 제약 | 의미 |
|---|---|---|---|
| `booth_id` | BIGINT | PK, FK → `booth.id` ON DELETE CASCADE | 부스 |
| `total_sales` | BIGINT | NOT NULL DEFAULT 0 | 완료 주문 항목 금액 합계 (`SUM(order_items.total_order_item_price)`) |
| `order_count` | BIGINT | NOT NULL DEFAULT 0 | 이 부스 메뉴가 포함된 완료 주문 수 (`COUNT(DISTINCT order_id)`) |
| `total_quantity` | BIGINT | NOT NULL DEFAULT 0 | 완료 주문 항목 수량 합계 |

`menu_sales_summary` — 메뉴별 완료 판매량·매출

| 컬럼 | 타입 | 제약 | 의미 |
|---|---|---|---|
| `booth_menu_id` | BIGINT | PK, FK → `booth_menu.id` ON DELETE CASCADE | 메뉴 |
| `quantity` | BIGINT | NOT NULL DEFAULT 0 | 완료 주문 항목 수량 합계 |
| `sales` | BIGINT | NOT NULL DEFAULT 0 | 완료 주문 항목 금액 합계 |

금액 컬럼은 policy 4.2의 `INT`(KRW) 관례 대신 **BIGINT**를 쓴다 — 합계라서 단일 금액보다 범위가 크다 (부스 하나의 누적 매출이 21억을 넘을 수 있다).

### 2.3 비즈니스 규칙 / 불변식

- **R1** 두 테이블의 값은 언제나 "현재 `COMPLETED`인 주문"을 원본 집계했을 때와 같다.
  - 부스: `SELECT bm.booth_id, SUM(oi.total_order_item_price), COUNT(DISTINCT oi.order_id), SUM(oi.quantity) FROM order_items oi JOIN orders o … JOIN booth_menu bm … WHERE o.order_status='COMPLETED' GROUP BY bm.booth_id`
  - 메뉴: `SELECT oi.booth_menu_id, SUM(oi.quantity), SUM(oi.total_order_item_price) … GROUP BY oi.booth_menu_id`
- **R2** 증감 시점 — `OrderStatus` 전이 중 완료 여부가 바뀌는 것은 두 가지뿐이다 (`OrderStatus.canChangeTo` 기준):
  - 이전 ≠ COMPLETED, 이후 = COMPLETED → **+1배** 반영
  - 이전 = COMPLETED, 이후 ≠ COMPLETED (`COMPLETED → COOKING`) → **−1배** 반영
  - 그 외 전이(WAITING↔COOKING, →CANCELED, CANCELED→WAITING)와 같은 상태로의 변경은 반영하지 않는다.
- **R3** 한 주문의 부스 `order_count` 증감은 **그 주문에 그 부스 메뉴가 하나라도 있으면 1**이다 (`COUNT(DISTINCT order_id)`와 같은 의미).
- **R4** 증감은 DB 원자 연산(`col = col + ?`)으로만 한다. 애플리케이션에서 읽고 더해 쓰지 않는다.
- **R5** 감소로 0이 된 행은 지우지 않고 0으로 남긴다. 조회는 `order_count > 0`(부스 TOP) / `quantity > 0`(메뉴 TOP)으로 거른다 — 기존 쿼리가 "완료 주문이 있는 것만" 보여 주던 의미와 같다.

### 2.4 이벤트 (해당 시)

해당 없음 — SSE·주문 이벤트 발행은 바꾸지 않는다. 집계 갱신은 이벤트 리스너가 아니라 `updateOrderStatus` 트랜잭션 안에서 직접 호출한다 (ADR-0006 구현 규칙: `AFTER_COMMIT`·`@Async`로 빼면 주문과 통계가 어긋날 수 있다).

## 3. 클래스 / 시그니처 정의

### 3.1 Controller

변경 없음.

### 3.2 Service

```java
package com.skulikelion.festival.domain.statistics.service;

/** 주문 완료 여부 변화를 매출 사전 집계 테이블에 반영한다. (LLD-0008) */
public interface SalesSummaryService {
  /** R2에 따라 +1/−1배를 반영하고, 완료 여부가 바뀌지 않으면 아무것도 하지 않는다. 호출자의 트랜잭션에 참여한다. */
  void applyStatusChange(Long orderId, OrderStatus previousStatus, OrderStatus newStatus);
}

@Service @RequiredArgsConstructor
public class SalesSummaryServiceImpl implements SalesSummaryService {
  private final SalesSummaryRepository salesSummaryRepository;
  @Override @Transactional
  public void applyStatusChange(Long orderId, OrderStatus previousStatus, OrderStatus newStatus) { … }
}
```

`OrderServiceImpl.updateOrderStatus` — `order.changeOrderStatus(newOrderStatus)` 이후, 상태가 실제로 바뀐 경우에만(기존 early return 뒤) `salesSummaryService.applyStatusChange(orderId, previousStatus, newOrderStatus)`를 호출한다. `cancelOrder`는 COMPLETED에서 출발할 수 없으므로(`COMPLETED.canChangeTo(CANCELED) == false`) 호출하지 않는다.

`StatisticsService`/`StatisticsServiceImpl` — 변경 없음 (리포지토리 메서드 시그니처가 그대로다).

### 3.3 Repository

```java
package com.skulikelion.festival.domain.statistics.repository;

public interface SalesSummaryRepository extends Repository<Order, Long> {
  /** 주문 하나의 항목을 부스별로 모아 sign(+1/−1)배만큼 booth_sales_summary에 upsert한다. 반환: 영향받은 행 수 */
  @Modifying @Query(nativeQuery = true, value = UPSERT_BOOTH)
  int applyBoothSales(@Param("orderId") Long orderId, @Param("sign") int sign);

  /** 주문 하나의 항목을 메뉴별로 모아 sign배만큼 menu_sales_summary에 upsert한다. */
  @Modifying @Query(nativeQuery = true, value = UPSERT_MENU)
  int applyMenuSales(@Param("orderId") Long orderId, @Param("sign") int sign);
}
```

`StatisticsRepository` — 메서드 시그니처 유지, SQL만 8.1처럼 교체.

### 3.4 조회 전용 서비스

해당 없음 (CQRS 미도입).

### 3.5 DTO

변경 없음 (`BoothSalesRow`, `MenuSalesRow` 프로젝션 컬럼 별칭을 그대로 맞춘다).

## 4. 패키지 / 클래스 구조

```
domain/statistics/
├── repository/
│   ├── StatisticsRepository.java        (SQL 교체)
│   └── SalesSummaryRepository.java      (신규)
└── service/
    ├── SalesSummaryService.java         (신규)
    └── SalesSummaryServiceImpl.java     (신규)
domain/order/service/OrderServiceImpl.java  (SalesSummaryService 주입·호출)
src/main/resources/db/migration/V22__create_sales_summary_tables.sql
scripts/perf/rebuild_sales_summary.sql
```

도메인 간 참조는 AGENTS.md 3.1대로 `order` 서비스가 `statistics`의 서비스를 호출한다.

## 5. 시퀀스 흐름

```
PATCH /api/orders/{id}/status (COOKING → COMPLETED)
 └ OrderServiceImpl.updateOrderStatus  @Transactional
    ├ order.changeOrderStatus(COMPLETED)           (dirty checking — 커밋 시 UPDATE)
    ├ SalesSummaryService.applyStatusChange(id, COOKING, COMPLETED)
    │   ├ applyBoothSales(id, +1)  → INSERT … SELECT … ON DUPLICATE KEY UPDATE
    │   └ applyMenuSales(id, +1)
    ├ publishEvent(OrderStatusChangedEvent)        (기존 그대로)
    └ COMMIT  — 주문 상태와 집계가 함께 반영되거나 함께 롤백된다

GET /api/statistics/booths/top
 └ booth_sales_summary 정렬 인덱스에서 10행 → booth·departments·universities PK 조인 → 순위
```

## 6. API 명세

변경 없음 — `docs/api-spec/statistics.md`의 응답 필드·순위 의미·커서 형식을 그대로 유지한다.

## 7. 영속성 / 스키마 변경

### 7.1 마이그레이션

`V22__create_sales_summary_tables.sql`

```sql
CREATE TABLE booth_sales_summary (
    booth_id       BIGINT NOT NULL,
    total_sales    BIGINT NOT NULL DEFAULT 0,
    order_count    BIGINT NOT NULL DEFAULT 0,
    total_quantity BIGINT NOT NULL DEFAULT 0,
    PRIMARY KEY (booth_id),
    KEY idx_booth_sales_summary_rank (total_sales DESC, booth_id),
    CONSTRAINT fk_booth_sales_summary_booth FOREIGN KEY (booth_id) REFERENCES booth (id) ON DELETE CASCADE
);

CREATE TABLE menu_sales_summary (
    booth_menu_id BIGINT NOT NULL,
    quantity      BIGINT NOT NULL DEFAULT 0,
    sales         BIGINT NOT NULL DEFAULT 0,
    PRIMARY KEY (booth_menu_id),
    KEY idx_menu_sales_summary_quantity (quantity DESC, sales DESC, booth_menu_id),
    KEY idx_menu_sales_summary_sales (sales DESC, quantity DESC, booth_menu_id),
    CONSTRAINT fk_menu_sales_summary_booth_menu FOREIGN KEY (booth_menu_id) REFERENCES booth_menu (id) ON DELETE CASCADE
);
-- 이어서 7.2 백필
```

### 7.2 기존 데이터 백필 / 롤백

- 백필(같은 V22 안): R1의 원본 집계를 `INSERT INTO … SELECT`로 넣는다. 10만 건 기준 실측 약 1~1.2 s(프로토타입).
- 재집계 스크립트 `scripts/perf/rebuild_sales_summary.sql`: `DELETE FROM` 두 테이블 → 같은 백필 SQL. **LOAD DATA로 주문을 적재한 뒤(LLD-0006 절차 마지막) 반드시 실행**하고, 불일치가 의심될 때 복구 절차로도 쓴다.
- 롤백: `StatisticsRepository` SQL을 원복하고 `DROP TABLE menu_sales_summary, booth_sales_summary` 를 담은 새 마이그레이션 추가 (기존 V22는 수정하지 않는다).

### 7.3 ERD 갱신

- [x] `docs/erd/erd-0002-university-schema.md`에 두 테이블과 인덱스 추가, 적용 마이그레이션 목록에 V15~V22 반영

## 8. 인덱스 / 쿼리 설계

### 8.1 대상 쿼리

**부스 매출 TOP 10** — 정렬 인덱스에서 N건만 먼저 자르고, 그 N건에만 순위를 매긴다.

```sql
SELECT ROW_NUMBER() OVER (ORDER BY t.total_sales DESC, t.booth_id ASC) AS salesRank,
       t.booth_id AS boothId, u.name AS universityName, d.name AS departmentName,
       t.total_sales AS totalSales, t.order_count AS orderCount, t.total_quantity AS totalQuantity
FROM (SELECT booth_id, total_sales, order_count, total_quantity
      FROM booth_sales_summary WHERE order_count > 0
      ORDER BY total_sales DESC, booth_id ASC LIMIT :limit) t
JOIN booth b ON b.id = t.booth_id
JOIN departments d ON d.id = b.department_id
JOIN universities u ON u.id = d.university_id
ORDER BY salesRank
```

**부스 매출 검색** — 순위가 "전체 부스 기준"이어야 하므로(ADR-0005) 전체 부스 순위는 유지하되, 집계 파생 테이블을 `LEFT JOIN booth_sales_summary s ON s.booth_id = b.id`로 바꾼다 (컬럼명 `s.total_sales/order_count/total_quantity` 동일). 14,093행 순위 계산만 남는다.

**부스별 인기 메뉴** — `MENU_SALES` 파생 테이블을 `menu_sales_summary`로 바꾼다 (`LEFT JOIN menu_sales_summary s ON s.booth_menu_id = bm.id`, 컬럼명 `s.quantity/sales` 동일). 커서·정렬 키는 LLD-0007 그대로.

**메뉴 TOP 10 (판매량/수익)** — 부스 TOP과 같은 "먼저 자르기":

```sql
SELECT ROW_NUMBER() OVER (ORDER BY t.quantity DESC, t.sales DESC, t.booth_menu_id ASC) AS menuRank, …
FROM (SELECT booth_menu_id, quantity, sales FROM menu_sales_summary WHERE quantity > 0
      ORDER BY quantity DESC, sales DESC, booth_menu_id ASC LIMIT :limit) t
JOIN booth_menu bm ON bm.id = t.booth_menu_id JOIN booth b … JOIN departments d … JOIN universities u …
ORDER BY menuRank
-- 수익순은 ORDER BY sales DESC, quantity DESC, booth_menu_id ASC
```

**집계 증감 (부스)** — `:sign`은 +1/−1.

```sql
INSERT INTO booth_sales_summary (booth_id, total_sales, order_count, total_quantity)
SELECT dt.booth_id, dt.sales, dt.cnt, dt.qty FROM (
  SELECT bm.booth_id AS booth_id,
         :sign * SUM(oi.total_order_item_price) AS sales,
         :sign AS cnt,
         :sign * SUM(oi.quantity) AS qty
  FROM order_items oi JOIN booth_menu bm ON bm.id = oi.booth_menu_id
  WHERE oi.order_id = :orderId
  GROUP BY bm.booth_id) dt
ON DUPLICATE KEY UPDATE total_sales = total_sales + dt.sales,
                        order_count = order_count + dt.cnt,
                        total_quantity = total_quantity + dt.qty
```

**집계 증감 (메뉴)** — 같은 형태, `GROUP BY oi.booth_menu_id`, `quantity = quantity + dt.qty, sales = sales + dt.sales`.
`order_items.order_id`에는 FK 인덱스(`fk_order_items_order`)가 있어 주문 하나의 항목만 읽는다.

### 8.2 실행 계획 비교

| 쿼리 | Before | After (프로토타입, ADR-0006) |
|---|---|---|
| 부스 TOP 10 | `orders` 스캔 → `order_items` 202,386행 → `booth_menu` PK 202,386회 → sort·group → 14,093행 window, **0.52 s** | `booth_sales_summary` 정렬 인덱스 → 10행 → PK 조인 3회×10, **0.01 s** |
| 메뉴 TOP 10 | 같은 20만 행 집계 + 41,701행 window, **0.47 s** | `menu_sales_summary` 인덱스 → 10행, **0.01 s** |
| 부스 검색 / 인기 메뉴 | 20만 행 집계 파생 테이블 포함 | 집계 테이블 PK 조인 (구현 후 측정해 13.4에 기록) |

### 8.3 추가/변경할 인덱스

| 인덱스 | 쓰는 쿼리 | 쓰기 비용 |
|---|---|---|
| `booth_sales_summary` PK(booth_id) | upsert, 검색 LEFT JOIN | 완료/완료취소 시 부스 1행 |
| `idx_booth_sales_summary_rank (total_sales DESC, booth_id)` | 부스 TOP 10 | 같은 행 갱신 시 인덱스 재배치 |
| `menu_sales_summary` PK(booth_menu_id) | upsert, 인기 메뉴 LEFT JOIN | 완료/완료취소 시 메뉴 평균 2.7행 |
| `idx_menu_sales_summary_quantity`, `idx_menu_sales_summary_sales` | 메뉴 TOP 10 판매량/수익 | 같은 행 갱신 시 인덱스 2개 재배치 |

**느려지는 쓰기 경로**: 주문 상태 변경(완료/완료취소)뿐. 주문 생성(`POST /api/booths/{id}/orders`)·`orders`/`order_items` 테이블에는 인덱스를 추가하지 않는다.

## 9. 데이터 생성 스펙

해당 없음 (대량 적재 작업 아님). 측정 데이터는 LLD-0006 2단계(누적 10만 건) 적재 상태를 그대로 쓴다.

## 10. 캐싱 / Read Model

해당 없음 — 캐싱하지 않는다 (ADR-0006 옵션 3 기각). 집계 테이블은 같은 MySQL·같은 트랜잭션에서 갱신되므로 **정합성 지연 0초**다.

## 11. 트랜잭션 / 동시성 / 멱등성

- 집계 증감은 `updateOrderStatus`의 트랜잭션에 참여한다 (`@Transactional` 기본 전파 REQUIRED). 하나라도 실패하면 주문 상태 변경까지 롤백된다.
- 동시성: 같은 부스·메뉴 행을 두 트랜잭션이 동시에 증감하면 `INSERT … ON DUPLICATE KEY UPDATE`가 행 잠금을 잡아 **직렬화**한다. 값은 원자적으로 더해지므로 유실되지 않는다. 같은 주문을 두 관리자가 동시에 완료하는 경우는 기존과 같이 `Order` 상태 전이 검증에 맡긴다 (policy 9.1 — 동일 상태 재요청은 early return으로 반영 안 됨).
- 잠금 순서: 부스 → 메뉴 순서로 항상 같은 순서로 갱신해 교착 가능성을 줄인다.

## 12. 예외 및 에러 정책

신규 에러 코드 없음. 증감 SQL 실패(DB 예외)는 기존 전역 예외 처리로 500이 되고 트랜잭션 전체가 롤백된다.

## 13. 테스트 계획

### 13.1 단위 테스트 — TDD 사이클 대상

| # | 대상 | 동작 |
|---|---|---|
| U1 | `SalesSummaryServiceImpl` | COOKING → COMPLETED 이면 `applyBoothSales(id, 1)`, `applyMenuSales(id, 1)`을 부스 → 메뉴 순으로 호출한다 |
| U2 | `SalesSummaryServiceImpl` | COMPLETED → COOKING 이면 sign −1로 두 메서드를 호출한다 |
| U3 | `SalesSummaryServiceImpl` | 완료 여부가 바뀌지 않는 전이(WAITING→COOKING, COOKING→CANCELED, COMPLETED→COMPLETED)는 리포지토리를 호출하지 않는다 |
| U4 | `OrderServiceImpl.updateOrderStatus` | 상태가 실제로 바뀌면 `salesSummaryService.applyStatusChange(orderId, 이전, 이후)`를 호출하고, 같은 상태면 호출하지 않는다 |

### 13.2 통합 테스트 (Testcontainers MySQL)

| # | 대상 | 동작 |
|---|---|---|
| I1 | `SalesSummaryRepository` | 두 부스의 메뉴가 섞인 주문을 +1 반영하면 부스별 매출·주문 수(부스당 1)·수량과 메뉴별 수량·매출이 원본 항목 합계와 같다 |
| I2 | `SalesSummaryRepository` | 같은 부스 주문 두 건을 반영하면 누적되고, 그중 한 건을 −1 반영하면 그 몫만 빠진다 (행은 0이 되어도 남는다) |
| I3 | 통계 API | 집계 테이블에만 있는 값(원본 주문 없음)이 부스 TOP 10·메뉴 TOP 10·부스 검색·부스별 인기 메뉴에 나타난다 — 조회가 집계 테이블을 읽는다는 것을 고정 |
| I4 | 통계 API (기존 회귀) | `StatisticsApiIntegrationTest` 기존 시나리오 전부 통과. 단, 완료 주문 픽스처는 실제 경로처럼 **완료 반영(`applyStatusChange(id, COOKING, COMPLETED)`)까지** 수행하도록 바꾼다 |
| I5 | 마이그레이션 | V22 백필 결과가 R1 원본 집계와 일치 (로컬 10만 건 DB에서 검증 SQL로 확인 — 13.4) |

### 13.3 분산 환경 검증

스키마 변경이므로 policy 17.2 대상.
- `start.bat`로 3인스턴스 동시 기동 시 V22가 한 번만 적용되는지 (`flyway_schema_history`에 V22 1행, success=1)
- Nginx `:8888`로 주문 상태를 COMPLETED로 바꾼 뒤 통계 TOP 10에 즉시 반영되는지

### 13.4 성능 측정

| 측정 | 조건 | Before | After |
|---|---|---|---|
| 쿼리 단독 (7회 중앙값) | MySQL 단독, 10만 건 | 부스 TOP 0.52 s / 메뉴 TOP 0.47 s | 둘 다 < 0.01 s, 부스 검색 0.05 s |
| Gatling p95·실패율 5+1개 시나리오 | 앱 3대 + Nginx, 통계 초당 5건 80초 | p95 8,284~8,847 ms, 실패 17.8~29.4% (인기 메뉴 408 ms) | **p95 24~106 ms, 실패 0%** (상세 ADR-0006 결과) |
| 백필 정합성 | 원본 집계 vs 집계 테이블 차이 행 수 | — | **0행** (부스·메뉴 모두) |

13.3 결과: V22 1회 적용(app-01), Nginx 경유 완료/완료취소가 집계에 즉시·정확히 반영됨 (ADR-0006 "분산 환경 검증").

## 14. 미해결 질문 (Open Questions)

- 메뉴 가격이 0원인 메뉴만 판 부스는 `order_count > 0`이지만 매출 0이라 기존 쿼리에서는 "주문 없는 부스"와 id 순으로 섞여 순위가 매겨졌다. 새 쿼리에서는 주문 있는 부스끼리만 순위가 매겨진다 — 0원 메뉴가 실제로 없으므로 수용한다.
- LOAD DATA 적재 후 재집계를 잊는 위험 — LLD-0006 적재 절차 문서에 단계 추가 (후속).
