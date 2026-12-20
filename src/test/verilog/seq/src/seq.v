module seq(
    input clk, input rst, input en, input we, input [3:0] addr, input [7:0] din,
    output reg [7:0] count, output reg [7:0] areg, output [7:0] dout, output reg [7:0] q,
    output reg [7:0] boot = 8'd42);
    reg [7:0] ram [0:15];
    always @(posedge clk)
        if (rst) count <= 8'd0;
        else if (en) count <= count + 8'd1;
    always @(posedge clk or posedge rst)
        if (rst) areg <= 8'hA5;
        else if (en) areg <= din;
    always @(posedge clk) begin
        if (we) ram[addr] <= din;
        q <= ram[addr];
        boot <= boot + 8'd1;
    end
    assign dout = ram[addr];
endmodule
