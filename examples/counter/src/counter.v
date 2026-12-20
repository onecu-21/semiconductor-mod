// A 4-bit counter that advances about once a second.
module counter(input clk, input rst, output [3:0] out);
    reg [31:0] count = 0;
    always @(posedge clk)
        if (rst) count <= 0;
        else count <= count + 1;
    assign out = count[19:16];
endmodule
