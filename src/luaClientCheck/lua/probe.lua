local total = 0
private = 0

function meet()
    private = private + 1
    local n = 0
    for i = 1, 50000 do n = n + i end
    probe.arrive()
    flow.sleep(5)
    probe.resume()
    assert(n == 1250025000 and private == 1)
end

function add()
    private = private + 1
    total = total + 1
    probe.worker()
end

function verify()
    assert(private == 65)
    assert(total == 128)
    probe.serial()
end
