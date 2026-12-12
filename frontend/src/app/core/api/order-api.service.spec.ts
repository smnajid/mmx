import { TestBed } from '@angular/core/testing';
import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { OrderStatus } from '../models/order-status.enum';
import { OrderType } from '../models/order-type.enum';
import { OrderApiService } from './order-api.service';

describe('OrderApiService', () => {
  let service: OrderApiService;
  let httpMock: HttpTestingController;

  beforeEach(() => {
    TestBed.configureTestingModule({
      providers: [provideHttpClient(), provideHttpClientTesting()],
    });
    service = TestBed.inject(OrderApiService);
    httpMock = TestBed.inject(HttpTestingController);
  });

  afterEach(() => {
    httpMock.verify();
  });

  it('listExecutedTermOrders calls GET …/term/executed', () => {
    service.listExecutedTermOrders('t1', { page: 2, size: 10 }).subscribe();
    const req = httpMock.expectOne(
      '/api/v1/orders/term/executed?page=2&size=10'
    );
    expect(req.request.method).toBe('GET');
    expect(req.request.headers.get('X-User-Id')).toBe('t1');
    req.flush({ content: [], totalElements: 0, page: 2, size: 10 });
  });

  it('listExecutedOnCallOrders calls GET …/oncall/executed', () => {
    service.listExecutedOnCallOrders('t2').subscribe();
    const req = httpMock.expectOne('/api/v1/orders/oncall/executed');
    expect(req.request.method).toBe('GET');
    expect(req.request.headers.get('X-User-Id')).toBe('t2');
    req.flush({ content: [], totalElements: 0, page: 0, size: 20 });
  });

  it('listClientOrders calls GET …/client with orderType, repeated status, page and size', () => {
    service
      .listClientOrders('rep1', {
        orderType: OrderType.ON_CALL,
        status: [OrderStatus.ROUTED, OrderStatus.EXECUTED],
        page: 1,
        size: 20,
      })
      .subscribe();
    const req = httpMock.expectOne((r) => r.url === '/api/v1/orders/client');
    expect(req.request.method).toBe('GET');
    expect(req.request.headers.get('X-User-Id')).toBe('rep1');
    expect(req.request.params.get('orderType')).toBe('ON_CALL');
    expect(req.request.params.getAll('status')).toEqual(['ROUTED', 'EXECUTED']);
    expect(req.request.params.get('page')).toBe('1');
    expect(req.request.params.get('size')).toBe('20');
    req.flush({ content: [], totalElements: 0, page: 1, size: 20 });
  });

  it('listClientOrders omits status when no filter is given', () => {
    service.listClientOrders('rep1', { orderType: OrderType.TERM }).subscribe();
    const req = httpMock.expectOne((r) => r.url === '/api/v1/orders/client');
    expect(req.request.params.has('status')).toBe(false);
    req.flush({ content: [], totalElements: 0, page: 0, size: 20 });
  });
});
