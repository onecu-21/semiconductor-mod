// One 32-bit xorshift result per eight instructions. See loop.s.
module bench(input clk, input reset, output reg [31:0] count, output reg [31:0] result);
    wire [29:0] pc;
    wire [31:0] insn =
        pc == 0 ? 32'h00100093 :
        pc == 1 ? 32'h00d09113 :
        pc == 2 ? 32'h0020c0b3 :
        pc == 3 ? 32'h0110d113 :
        pc == 4 ? 32'h0020c0b3 :
        pc == 5 ? 32'h00509113 :
        pc == 6 ? 32'h0020c0b3 :
        pc == 7 ? 32'h10102023 :
        pc == 8 ? 32'hfe5ff06f : 32'h00000013;
    wire [31:0] data;
    wire write;
    always @(posedge clk) begin
        if (reset) begin
            result <= 1;
            count <= 0;
        end else if (write) begin
            result <= data;
            count <= count + 1;
        end
    end

`ifdef PICO
    wire [31:0] addr;
    wire [3:0] strb;
    wire valid;
    assign pc = addr[31:2];
    assign write = valid && strb == 15 && addr == 256;
    picorv32 #(.BARREL_SHIFTER(`BARREL)) cpu(
        .clk(clk), .resetn(!reset), .mem_valid(valid), .mem_ready(1'b1),
        .mem_addr(addr), .mem_wdata(data), .mem_wstrb(strb), .mem_rdata(insn),
        .irq(0), .pcpi_wr(1'b0), .pcpi_rd(0), .pcpi_wait(1'b0), .pcpi_ready(1'b0));
`elsif VEXII
    wire fetch, fid, cmd, did, we;
    wire [31:0] addr, fetch_addr;
    reg fetch_rsp, fetch_id, data_rsp, data_id;
    reg [31:0] word;
    assign pc = fetch_addr[31:2];
    assign write = cmd && we && addr == 256;
    always @(posedge clk) begin
        fetch_rsp <= fetch && !reset;
        fetch_id <= fid;
        word <= insn;
        data_rsp <= cmd && !reset;
        data_id <= did;
    end
    VexiiRiscv cpu(.clk(clk), .reset(reset),
        .FetchCachelessPlugin_logic_bus_cmd_valid(fetch), .FetchCachelessPlugin_logic_bus_cmd_ready(1'b1),
        .FetchCachelessPlugin_logic_bus_cmd_payload_id(fid), .FetchCachelessPlugin_logic_bus_cmd_payload_address(fetch_addr),
        .FetchCachelessPlugin_logic_bus_rsp_valid(fetch_rsp), .FetchCachelessPlugin_logic_bus_rsp_payload_id(fetch_id),
        .FetchCachelessPlugin_logic_bus_rsp_payload_error(1'b0), .FetchCachelessPlugin_logic_bus_rsp_payload_word(word),
        .PrivilegedPlugin_logic_rdtime(64'd0), .PrivilegedPlugin_logic_harts_0_int_m_timer(1'b0),
        .PrivilegedPlugin_logic_harts_0_int_m_software(1'b0), .PrivilegedPlugin_logic_harts_0_int_m_external(1'b0),
        .LsuCachelessPlugin_logic_bus_cmd_valid(cmd), .LsuCachelessPlugin_logic_bus_cmd_ready(1'b1),
        .LsuCachelessPlugin_logic_bus_cmd_payload_id(did), .LsuCachelessPlugin_logic_bus_cmd_payload_write(we),
        .LsuCachelessPlugin_logic_bus_cmd_payload_address(addr), .LsuCachelessPlugin_logic_bus_cmd_payload_data(data),
        .LsuCachelessPlugin_logic_bus_rsp_valid(data_rsp), .LsuCachelessPlugin_logic_bus_rsp_payload_id(data_id),
        .LsuCachelessPlugin_logic_bus_rsp_payload_error(1'b0), .LsuCachelessPlugin_logic_bus_rsp_payload_data(0));
`else
    wire icyc, istb, dcyc, dstb, we;
    wire [29:0] addr;
    wire [3:0] sel;
    assign write = dcyc && dstb && we && addr == 64 && sel == 15;
    VexRiscv cpu(.clk(clk), .reset(reset), .externalResetVector(0),
        .timerInterrupt(1'b0), .softwareInterrupt(1'b0), .externalInterruptArray(0),
        .iBusWishbone_CYC(icyc), .iBusWishbone_STB(istb), .iBusWishbone_ADR(pc),
        .iBusWishbone_ACK(icyc && istb), .iBusWishbone_DAT_MISO(insn), .iBusWishbone_ERR(1'b0),
        .dBusWishbone_CYC(dcyc), .dBusWishbone_STB(dstb), .dBusWishbone_ADR(addr),
        .dBusWishbone_ACK(dcyc && dstb), .dBusWishbone_DAT_MISO(0), .dBusWishbone_ERR(1'b0),
        .dBusWishbone_WE(we), .dBusWishbone_SEL(sel), .dBusWishbone_DAT_MOSI(data));
`endif
endmodule
