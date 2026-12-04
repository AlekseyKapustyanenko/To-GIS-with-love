// Перехват виртуального ZenithRouteDataFactory::create_zenith_route_data(this, const IRouteMapObjectPtr&, …) → ZenithRouteData (sret в x8).
// Сохраняем все регистры аргументов (x0–x8, q0–q7), зовём bc_observe_create(x1), восстанавливаем и прыгаем в оригинал.
    .text
    .global bc_create_stub
    .hidden bc_create_stub
    .hidden bc_orig_create
    .hidden bc_observe_create
    .type bc_create_stub, %function
bc_create_stub:
    stp x29, x30, [sp, #-224]!
    mov x29, sp
    stp x0, x1, [sp, #16]
    stp x2, x3, [sp, #32]
    stp x4, x5, [sp, #48]
    stp x6, x7, [sp, #64]
    str x8, [sp, #80]
    stp q0, q1, [sp, #96]
    stp q2, q3, [sp, #128]
    stp q4, q5, [sp, #160]
    stp q6, q7, [sp, #192]
    mov x0, x1
    bl bc_observe_create
    ldp x0, x1, [sp, #16]
    ldp x2, x3, [sp, #32]
    ldp x4, x5, [sp, #48]
    ldp x6, x7, [sp, #64]
    ldr x8, [sp, #80]
    ldp q0, q1, [sp, #96]
    ldp q2, q3, [sp, #128]
    ldp q4, q5, [sp, #160]
    ldp q6, q7, [sp, #192]
    ldp x29, x30, [sp], #224
    adrp x16, bc_orig_create
    ldr x16, [x16, :lo12:bc_orig_create]
    br x16
    .size bc_create_stub, .-bc_create_stub
